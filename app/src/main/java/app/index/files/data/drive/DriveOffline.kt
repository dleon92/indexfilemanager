package app.index.files.data.drive

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.OperationCanceledException
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import app.index.files.R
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
 * arquivos marcados ficam baixados no aparelho. Pastas marcadas valem com as subpastas; a
 * sincronização (só do Drive para o aparelho) baixa o que é novo ou mudou e apaga o que saiu do
 * Drive ou foi desmarcado.
 *
 * Cada marcação escolhe onde fica a cópia:
 * - pasta privada (padrão): drive_offline/<id do Drive>/<nome>, que só o Index enxerga;
 * - pasta pública: uma pasta do armazenamento compartilhado escolhida pelo usuário, com as
 *   subpastas do Drive e o nome real dos arquivos (outros apps e o índice de mídia enxergam).
 *   Na pasta pública o Index só apaga o que ele mesmo baixou e registrou (e que não foi mudado
 *   por fora); nunca a pasta escolhida.
 *
 * Tabelas (AppDb): drive_pins (o que foi marcado, com o tipo e a pasta pública) e drive_offline
 * (cada arquivo/pasta coberto por uma marcação, com o caminho e a data da cópia local).
 */
object DriveOffline {
    private const val TAG = "Drive"
    /** Espaço livre que a sincronização sempre deixa no aparelho. */
    private const val FREE_MARGIN = 500L * 1024 * 1024

    const val MODE_PRIVATE = 0
    const val MODE_PUBLIC = 1

    class Pin(
        val id: String, val rootId: Long, val isDir: Boolean, val name: String, val path: String, val parent: String,
        val mode: Int = MODE_PRIVATE, val dest: String = "", val upload: Boolean = false,
        /** Pasta protegida onde fica (id da [app.index.files.security.VaultEntry]); "" = fora delas. */
        val vault: String = "",
    ) {
        /** Dentro de uma pasta bloqueada: só na pasta privada, sem nome nem caminho no banco. */
        val isLocked get() = vault.isNotEmpty()
        val isPublic get() = mode == MODE_PUBLIC && dest.isNotEmpty() && !isLocked
        /** Pasta pública que também envia ao Drive o que for adicionado ou alterado nela. */
        val sendsUp get() = isPublic && upload
    }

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
    /** Caminho de cada cópia já baixada (as de antes da v15 ficam de fora: lugar deduzido pelo id). */
    @Volatile private var paths: Map<String, String> = emptyMap()
    @Volatile private var loaded = false
    @Volatile var status = Status(false, 0, 0, RESULT_NONE)
        private set
    @Volatile private var signal: CancellationSignal? = null
    @Volatile private var again = false
    /** A pasta de uma marcação mudou com a sincronização rodando: para e recomeça já no lugar novo. */
    @Volatile private var restart = false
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

    private fun isPrivatePath(ctx: Context, path: String) = path.startsWith(dir(ctx).path + "/")

    /**
     * Cópia local de [item], se já baixada e do mesmo tamanho (a data é conferida na
     * sincronização). Só disco e memória: pode ser chamada em qualquer thread.
     */
    fun localFile(ctx: Context, item: FileItem): File? {
        if (item.isDir || !isMarked(ctx, item.id)) return null
        val f = paths[item.id]?.let { File(it) } ?: copyIn(folderFor(ctx, item.id)) ?: return null
        return f.takeIf { it.isFile && (item.size <= 0 || it.length() == item.size) }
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
        val where = HashMap<String, String>()
        db.rawQuery("SELECT file_id, is_dir, local_size, parent, local_path FROM drive_offline", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val isDir = c.getInt(1) != 0
                if (isDir || c.getLong(2) >= 0) out.add(id)
                parentOf[id] = c.getString(3)
                if (isDir) dirs.add(id) else if (c.getLong(2) < 0) missing.add(c.getString(3))
                if (!isDir && c.getLong(2) >= 0 && c.getString(4).isNotEmpty()) where[id] = c.getString(4)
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
        paths = where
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
        AppDb.get(ctx).readableDatabase.rawQuery(
            "SELECT id, root_id, is_dir, name, path, parent, mode, dest, upload, vault FROM drive_pins ORDER BY name COLLATE NOCASE", null,
        ).use { c ->
            val out = ArrayList<Pin>(c.count)
            while (c.moveToNext()) {
                out.add(Pin(c.getString(0), c.getLong(1), c.getInt(2) != 0, c.getString(3), c.getString(4), c.getString(5), c.getInt(6), c.getString(7), c.getInt(8) != 0, c.getString(9)))
            }
            out
        }

    fun pin(ctx: Context, id: String): Pin? = pins(ctx).firstOrNull { it.id == id }

    /** Espaço usado pelas cópias locais (privadas e públicas). Fora da main thread. */
    fun usedBytes(ctx: Context): Long {
        val priv = dir(ctx).walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val pub = AppDb.get(ctx).readableDatabase.rawQuery(
            "SELECT COALESCE(SUM(local_size), 0) FROM drive_offline WHERE is_dir=0 AND local_size>0 AND local_path<>'' AND local_path NOT LIKE ?",
            arrayOf(dir(ctx).path + "/%"),
        ).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
        return priv + pub
    }

    // ---- Pasta pública ----

    /**
     * Pode gravar no armazenamento compartilhado pelo caminho: Android 11+ com "Acesso a todos os
     * arquivos"; Android 10 com a permissão de armazenamento no modo legado.
     */
    fun canUsePublic(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
                (Build.VERSION.SDK_INT < 29 || Environment.isExternalStorageLegacy())
        }

    private fun storageRoot(): File = runCatching { Environment.getExternalStorageDirectory().canonicalFile }.getOrDefault(Environment.getExternalStorageDirectory())

    private fun inside(child: String, parent: String) = child.lowercase().startsWith(parent.lowercase().trimEnd('/') + "/")

    private fun same(a: String, b: String) = a.trimEnd('/').equals(b.trimEnd('/'), ignoreCase = true)

    /**
     * Confere uma pasta pública escolhida. Devolve o caminho a guardar, ou o texto do motivo da
     * recusa ([Int]). Cria a pasta se ainda não existir. Fora da main thread.
     */
    fun checkDest(ctx: Context, path: String, exceptPin: String?): Any {
        val root = storageRoot()
        val f = runCatching { File(path).canonicalFile }.getOrNull() ?: return R.string.offline_dest_bad
        if (same(f.path, root.path)) return R.string.offline_dest_root
        if (!inside(f.path, root.path)) return R.string.offline_dest_not_shared
        val rel = f.path.substring(root.path.length + 1)
        if (rel.equals("Android", true) || rel.startsWith("Android/", true)) return R.string.offline_dest_android
        for (p in pins(ctx)) {
            if (p.id == exceptPin || !p.isPublic) continue
            if (same(p.dest, f.path) || inside(f.path, p.dest) || inside(p.dest, f.path)) return R.string.offline_dest_overlap
        }
        if (!f.isDirectory && !f.mkdirs()) return R.string.offline_dest_cant_write
        val probe = File(f, ".index-write-test")
        val ok = runCatching { probe.writeBytes(ByteArray(0)); true }.getOrDefault(false)
        probe.delete()
        if (!ok) return R.string.offline_dest_cant_write
        return f.path
    }

    private fun rememberDest(ctx: Context, mode: Int, dest: String) {
        if (mode != MODE_PUBLIC || dest.isEmpty()) return
        val p = Prefs.get(ctx)
        p.driveOfflineDests = p.driveOfflineDests + dest
    }

    /**
     * Troca onde fica a cópia de uma marcação (privada ⇄ pública, ou outra pasta pública). As
     * cópias já baixadas são movidas pela sincronização, sem baixar de novo. Fora da main thread.
     */
    fun setDest(ctx: Context, pinId: String, mode: Int, dest: String, upload: Boolean = false) {
        if (pin(ctx, pinId)?.isLocked == true) return // pasta bloqueada: sempre a privada
        rememberDest(ctx, mode, dest)
        AppDb.get(ctx).writableDatabase.update("drive_pins", ContentValues(3).apply {
            put("mode", mode)
            put("dest", if (mode == MODE_PUBLIC) dest else "")
            put("upload", if (mode == MODE_PUBLIC && upload) 1 else 0)
        }, "id=?", arrayOf(pinId))
        reload(ctx)
        changed()
        if (status.running) {
            // O que está baixando iria para o lugar antigo: para e recomeça no novo.
            restart = true
            signal?.cancel()
        }
    }

    // ---- Marcar e desmarcar ----

    private fun insertPin(
        ctx: Context, w: SQLiteDatabase, id: String, rootId: Long, isDir: Boolean, name: String, path: String, parent: String,
        mode0: Int, dest0: String, upload0: Boolean, vault: String,
    ) {
        // Pasta bloqueada: só a pasta privada, e nada que identifique a pasta fica no banco comum.
        val locked = vault.isNotEmpty()
        val mode = if (locked) MODE_PRIVATE else mode0
        val dest = if (locked) "" else dest0
        val upload = !locked && upload0
        w.insertWithOnConflict("drive_pins", null, ContentValues(11).apply {
            put("upload", if (isDir && mode == MODE_PUBLIC && dest.isNotEmpty() && upload) 1 else 0)
            put("id", id)
            put("root_id", rootId)
            put("is_dir", if (isDir) 1 else 0)
            put("name", if (locked) "" else name)
            put("path", if (locked) "" else path)
            put("parent", parent)
            put("added", System.currentTimeMillis())
            put("mode", if (isDir && mode == MODE_PUBLIC && dest.isNotEmpty()) MODE_PUBLIC else MODE_PRIVATE)
            put("dest", if (isDir && mode == MODE_PUBLIC) dest else "")
            put("vault", vault)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        if (isDir) rememberDest(ctx, mode, dest)
    }

    /**
     * Marca itens de uma pasta para ficarem offline. [parent] = id da pasta onde estão;
     * [parentPath] = caminho dela dentro da raiz ("" na raiz). [mode]/[dest] valem para pastas
     * (arquivos soltos ficam na pasta privada). Fora da main thread.
     */
    fun pin(
        ctx: Context, rootId: Long, parent: String, parentPath: String, items: List<FileItem>,
        mode: Int = MODE_PRIVATE, dest: String = "", upload: Boolean = false, vault: String = "",
    ) {
        val w = AppDb.get(ctx).writableDatabase
        w.beginTransaction()
        try {
            for (it in items) {
                if (!it.isDir && DriveSource.isGoogleDoc(it)) continue
                val path = if (it.isDir) listOf(parentPath, it.name).filter { s -> s.isNotEmpty() }.joinToString("/") else parentPath
                insertPin(ctx, w, it.id, rootId, it.isDir, it.name, path, parent, mode, dest, upload, vault)
            }
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
        reload(ctx)
        changed()
    }

    /** Uma pasta pelo id e pelo caminho dentro da raiz (pastas de leitura do Index Music). */
    fun pinFolder(ctx: Context, rootId: Long, folderId: String, name: String, path: String, mode: Int = MODE_PRIVATE, dest: String = "", upload: Boolean = false) {
        insertPin(ctx, AppDb.get(ctx).writableDatabase, folderId, rootId, true, name, path, "", mode, dest, upload, "")
        reload(ctx)
        changed()
    }

    /** A pasta raiz inteira (o caminho dos filhos dela é ""). */
    fun pinRoot(ctx: Context, rootId: Long, folderId: String, name: String, mode: Int = MODE_PRIVATE, dest: String = "", upload: Boolean = false, vault: String = "") {
        insertPin(ctx, AppDb.get(ctx).writableDatabase, folderId, rootId, true, name, "", "", mode, dest, upload, vault)
        reload(ctx)
        changed()
    }

    /** Uma cópia registrada no banco (antes de mudar o registro). */
    private class Old(val path: String, val size: Long, val mtime: Long, val modified: Long, val md5: String)

    private fun readOld(db: SQLiteDatabase, where: String?, args: Array<String>?): HashMap<String, Old> {
        val out = HashMap<String, Old>()
        db.rawQuery(
            "SELECT file_id, local_path, local_size, local_mtime, local_modified, local_md5 FROM drive_offline WHERE is_dir=0" + (where?.let { " AND $it" } ?: ""),
            args,
        ).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = Old(c.getString(1), c.getLong(2), c.getLong(3), c.getLong(4), c.getString(5))
        }
        return out
    }

    /**
     * Desmarca e apaga as cópias que nenhuma outra marcação cobre (não precisa de rede).
     * Devolve quantos itens eram marcações (os outros só fazem parte de uma pasta marcada).
     * Fora da main thread.
     */
    fun unpin(ctx: Context, ids: Collection<String>): Int {
        val w = AppDb.get(ctx).writableDatabase
        var removed = 0
        val before = HashMap<String, Old>()
        w.beginTransaction()
        try {
            for (id in ids) {
                before.putAll(readOld(w, "pin_id=?", arrayOf(id)))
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
        // Pasta pública: só o que o Index baixou e registrou.
        val scan = ArrayList<String>()
        for ((id, o) in before) {
            if (id in still || o.path.isEmpty() || isPrivatePath(ctx, o.path)) continue
            if (removeOwn(ctx, o, scan)) freed.add(id)
        }
        mediaScan(ctx, scan)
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

    /**
     * Apaga uma cópia da pasta pública só se ainda for a que o Index gravou (mesmo tamanho e
     * data); não baixada: só as partes ocultas dela. Depois, as subpastas que ficaram vazias.
     */
    private fun removeOwn(ctx: Context, o: Old, scan: MutableList<String>): Boolean {
        val f = File(o.path)
        var gone = false
        if (o.size >= 0) {
            if (f.isFile && f.length() == o.size && (o.mtime == 0L || f.lastModified() == o.mtime) && f.delete()) {
                scan.add(f.path)
                gone = true
            }
        } else {
            deleteParts(f, null)
        }
        pruneEmpty(ctx, f.parentFile)
        return gone
    }

    /** Partes ocultas de downloads de [dest] (".nome.<data>.part"), menos [keep]. */
    private fun deleteParts(dest: File, keep: File?) {
        val prefix = "." + dest.name + "."
        dest.parentFile?.listFiles()?.forEach {
            if (it.isFile && it != keep && it.name.startsWith(prefix) && it.name.endsWith(".part")) it.delete()
        }
    }

    /**
     * Remove [start] e as pastas acima dele enquanto estiverem realmente vazias, só dentro de uma
     * pasta pública já escolhida (nunca ela mesma) ou da pasta privada.
     */
    private fun pruneEmpty(ctx: Context, start: File?) {
        val stops = Prefs.get(ctx).driveOfflineDests.toList() + pins(ctx).filter { it.isPublic }.map { it.dest }
        val priv = dir(ctx).path
        var d = start
        var guard = 0
        while (d != null && guard++ < 64) {
            val p = d.path
            val allowed = inside(p, priv) || stops.any { inside(p, it) }
            if (!allowed || stops.any { same(it, p) }) return
            // File.delete numa pasta só funciona com ela vazia.
            if (!d.isDirectory || !d.delete()) return
            d = d.parentFile
        }
    }

    /** Avisa o índice de mídia (caminhos novos e antigos das cópias públicas), em lote. */
    private fun mediaScan(ctx: Context, list: List<String>) {
        val pub = list.filter { !isPrivatePath(ctx, it) }.distinct()
        if (pub.isEmpty()) return
        // Apagado: tira do índice também pelo caminho (o scan de um arquivo que não existe nem sempre tira).
        for (p in pub) {
            if (File(p).exists()) continue
            runCatching {
                @Suppress("DEPRECATION")
                ctx.contentResolver.delete(MediaStore.Files.getContentUri("external"), MediaStore.MediaColumns.DATA + "=?", arrayOf(p))
            }
        }
        runCatching { MediaScannerConnection.scanFile(ctx.applicationContext, pub.toTypedArray(), null, null) }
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
                restart = false
                result = try {
                    doSync(app)
                } catch (e: OperationCanceledException) {
                    RESULT_CANCELLED
                } catch (e: Exception) {
                    Log.w(TAG, "offline", e)
                    RESULT_FAILED
                }
                // Pasta de uma marcação trocada no meio: recomeça (o resto continua de onde estava).
                if (result == RESULT_CANCELLED && restart) {
                    again = true
                    result = RESULT_OK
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

    /** Arquivo do Drive coberto por [pin]; [rel] = subpastas dele dentro da pasta marcada. */
    private class Want(val item: FileItem, val pin: Pin, val parent: String, val rel: String)

    /** Trabalho da fila: baixar para [to], ou mover a cópia [from] (outro sistema de arquivos) para [to]. */
    private class Job(val w: Want, val to: File, val from: File?)

    private fun doSync(ctx: Context): Int {
        network(ctx).let { if (it != RESULT_OK) return it }
        val sig = CancellationSignal()
        signal = sig
        val cache = ListingCache(ctx)
        val want = LinkedHashMap<String, Want>()
        val dirs = LinkedHashMap<String, String>() // pasta -> marcação
        val dirParent = HashMap<String, String>()
        // Pasta pública que envia ao Drive: subpasta local (caminho relativo, minúsculas) -> pasta no Drive.
        val relIds = HashMap<String, HashMap<String, String>>()
        // 1. O que as marcações cobrem hoje no Drive (e a listagem salva, para navegar sem rede).
        // As de dentro primeiro: um arquivo coberto por duas fica com a marcação mais interna.
        val allPins = pins(ctx)
        // Pasta bloqueada que deixou de existir (desprotegida ou apagada): a marcação sai, com as cópias.
        val orphan = allPins.filter { it.isLocked && Vault.entry(ctx, it.vault) == null }.map { it.id }
        if (orphan.isNotEmpty()) unpin(ctx, orphan)
        // As de dentro primeiro: as das pastas bloqueadas não guardam caminho e ficam antes (cobrem
        // só o que está dentro delas; uma de fora que as contenha pula as pastas bloqueadas).
        val pinList = allPins.filter { it.id !in orphan }
            .sortedByDescending { if (it.isLocked) Int.MAX_VALUE else if (it.path.isEmpty()) 0 else it.path.count { c -> c == '/' } + 1 }
        for (p in pinList) {
            sig.throwIfCanceled()
            val root = Roots.get(ctx, p.rootId)
            if (root == null || !root.isDrive) continue
            // Fora das pastas bloqueadas: nada que esteja dentro delas (nem a própria marcação, se a
            // pasta foi bloqueada depois de marcada).
            if (!p.isLocked && (Vault.isHiddenRoot(ctx, root) || Vault.isHidden(ctx, p.rootId, p.id))) continue
            if (p.isDir) {
                fun walk(id: String, parent: String, path: String, rel: String, depth: Int) {
                    if (depth > 32 || id in dirs) return
                    sig.throwIfCanceled()
                    val items = DriveApi.children(ctx, id)
                    // Pasta bloqueada: a listagem fica só no índice cifrado dela (feito ao navegar), nunca no cache comum.
                    if (!p.isLocked) cache.write(p.rootId, id, path, items)
                    dirs[id] = p.id
                    dirParent[id] = parent
                    if (p.sendsUp) relIds.getOrPut(p.id) { HashMap() }[rel.lowercase()] = id
                    for (it in items) {
                        if (it.isDir) {
                            if (!Vault.isHidden(ctx, p.rootId, it.id)) {
                                walk(it.id, id, if (path.isEmpty()) it.name else "$path/${it.name}", if (rel.isEmpty()) safeName(it.name) else "$rel/${safeName(it.name)}", depth + 1)
                            }
                        } else if (!DriveSource.isGoogleDoc(it)) {
                            want.putIfAbsent(it.id, Want(it, p, id, rel))
                        }
                    }
                }
                walk(p.id, "", p.path, "", 0)
            } else {
                val it = DriveApi.children(ctx, p.parent).firstOrNull { c -> c.id == p.id }
                if (it != null) want.putIfAbsent(it.id, Want(it, p, p.parent, "")) else Log.i(TAG, "offline: arquivo marcado saiu do Drive")
            }
        }
        // 2. Registro do que fica no aparelho.
        val db = AppDb.get(ctx).writableDatabase
        val old = readOld(db, null, null)
        // 1b. Pastas públicas que enviam ao Drive: o que foi adicionado ou alterado por fora sobe antes.
        var upFailed = false
        val upPins = pinList.filter { it.sendsUp && it.id in relIds && it.id !in Prefs.get(ctx).driveOfflinePaused }
        if (upPins.isNotEmpty()) upFailed = !sendUp(ctx, upPins, want, old, relIds, dirs, dirParent, sig)

        fun actual(id: String, o: Old?): File? {
            if (o == null || o.size < 0) return null
            val f = if (o.path.isNotEmpty()) File(o.path) else copyIn(folderFor(ctx, id))
            return f?.takeIf { it.isFile }
        }

        /**
         * Cópia em dia: mesmo tamanho, sem mudança por fora (data do arquivo gravada) e, com o código
         * do conteúdo dos dois lados, o mesmo código. Sem código: data >= a do Drive.
         */
        fun good(w: Want): File? {
            val o = old[w.item.id] ?: return null
            val f = actual(w.item.id, o) ?: return null
            if (f.length() != w.item.size) return null
            if (o.mtime > 0 && f.lastModified() != o.mtime) return null
            val now = w.item.md5
            return if (o.md5.isNotEmpty() && now != null) f.takeIf { o.md5.equals(now, ignoreCase = true) } else f.takeIf { o.modified >= w.item.modified }
        }

        // Onde cada arquivo deve ficar. Pasta pública: nome real; repetidos ganham " (2)", " (3)"
        // (quem já tem nome o mantém) e nada de quem não é do Index é sobrescrito.
        val target = HashMap<String, File>()
        val byDir = LinkedHashMap<String, MutableList<Want>>()
        for (w in want.values) {
            if (!w.pin.isPublic) {
                target[w.item.id] = File(folderFor(ctx, w.item.id), if (w.pin.isLocked) lockedName(w.item) else safeName(w.item.name))
                continue
            }
            val d = if (w.rel.isEmpty()) File(w.pin.dest) else File(w.pin.dest, w.rel)
            byDir.getOrPut(d.path) { ArrayList() }.add(w)
        }
        for ((dPath, list) in byDir) {
            val d = File(dPath)
            val taken = HashSet<String>()
            val rest = ArrayList<Want>()
            for (w in list.sortedBy { it.item.id }) {
                val o = old[w.item.id]
                val f = if (o != null && o.size >= 0 && o.path.isNotEmpty()) File(o.path) else null
                if (f != null && same(f.parent.orEmpty(), d.path) && matchesBase(f.name, safeName(w.item.name)) && taken.add(f.name.lowercase())) {
                    target[w.item.id] = f
                } else {
                    rest.add(w)
                }
            }
            for (w in rest.sortedWith(compareBy({ it.item.name.lowercase() }, { it.item.id }))) {
                val base = safeName(w.item.name)
                val o = old[w.item.id]
                // Não baixado ainda: mantém o nome planejado antes (a parte baixada continua).
                val planned = o?.takeIf { it.size < 0 && it.path.isNotEmpty() }?.let { File(it.path) }
                if (planned != null && same(planned.parent.orEmpty(), d.path) && matchesBase(planned.name, base) &&
                    planned.name.lowercase() !in taken && !planned.exists()
                ) {
                    taken.add(planned.name.lowercase())
                    target[w.item.id] = planned
                    continue
                }
                var n = 1
                while (true) {
                    val cand = suffixed(base, n++)
                    if (cand.lowercase() in taken || File(d, cand).exists()) continue
                    taken.add(cand.lowercase())
                    target[w.item.id] = File(d, cand)
                    break
                }
            }
        }

        val todo = ArrayList<Job>()
        val moves = ArrayList<Job>()
        val scan = ArrayList<String>()
        val paused = Prefs.get(ctx).driveOfflinePaused
        val keepPrivate = HashSet<String>()
        db.beginTransaction()
        try {
            db.delete("drive_offline", null, null)
            for ((id, pin) in dirs) db.insertWithOnConflict("drive_offline", null, row(id, pin, true, -1, 0, dirParent[id].orEmpty(), -1), SQLiteDatabase.CONFLICT_IGNORE)
            for ((id, w) in want) {
                val o = old[id]
                val to = target[id]!!
                var f = good(w)
                // Renomeado ou movido no Drive (ou a marcação mudou de lugar): a cópia acompanha.
                if (f != null && f.path != to.path) {
                    to.parentFile?.mkdirs()
                    val from = f
                    if (!to.exists() && from.renameTo(to)) {
                        scan.add(from.path)
                        scan.add(to.path)
                        if (!isPrivatePath(ctx, from.path)) pruneEmpty(ctx, from.parentFile)
                        f = to
                    } else if (!to.exists() && w.pin.id !in paused) {
                        // Outro sistema de arquivos (privada ⇄ pública no Android 10): copia na fila.
                        moves.add(Job(w, to, from))
                    }
                }
                if (f == null) {
                    // Parte de uma versão planejada em outro lugar: não serve mais.
                    if (o != null && o.size < 0 && o.path.isNotEmpty() && o.path != to.path && !isPrivatePath(ctx, o.path)) {
                        deleteParts(File(o.path), null)
                    }
                    if (w.pin.id !in paused) todo.add(Job(w, to, null))
                }
                val at = f
                if (at != null && isPrivatePath(ctx, at.path)) keepPrivate.add(id)
                if (at == null && !w.pin.isPublic) keepPrivate.add(id)
                val md5 = if (at != null) o?.md5.orEmpty().ifEmpty { w.item.md5.orEmpty() } else ""
                db.insertWithOnConflict(
                    "drive_offline", null,
                    row(
                        id, w.pin.id, false, at?.length() ?: -1, if (at != null) o?.modified ?: 0 else 0, w.parent, w.item.size, md5,
                        (at ?: to).path, at?.lastModified() ?: 0,
                    ),
                    SQLiteDatabase.CONFLICT_IGNORE,
                )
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
            if (id !in keepPrivate) {
                if (id !in want) gone.add(id)
                f.deleteRecursively()
            }
        }
        for ((id, o) in old) {
            if (id in want || o.path.isEmpty() || isPrivatePath(ctx, o.path)) continue
            if (removeOwn(ctx, o, scan)) gone.add(id)
        }
        mediaScan(ctx, scan)
        scan.clear()
        reload(ctx)
        val queue = moves + todo
        val bytesTotal = queue.sumOf { it.w.item.size.coerceAtLeast(0) }
        bytesDone = 0
        current = null
        status = Status(true, 0, queue.size, RESULT_NONE, bytesTotal)
        OfflineService.progress(ctx, 0, queue.size)
        changed()
        // 4. Cópias a mover entre sistemas de arquivos e downloads (novos e alterados).
        val fresh = ArrayList<String>()
        var result = if (upFailed) RESULT_FAILED else RESULT_OK
        try {
            for ((i, job) in queue.withIndex()) {
                sig.throwIfCanceled()
                val w = job.w
                val dest0 = job.to
                dest0.parentFile?.mkdirs()
                if (freeSpace(dest0.parentFile) - w.item.size < FREE_MARGIN) {
                    result = RESULT_NO_SPACE
                    break
                }
                if (job.from == null) network(ctx).let { if (it != RESULT_OK) return it }
                // Pausada enquanto esperava a vez.
                if (w.pin.id in Prefs.get(ctx).driveOfflinePaused) continue
                val pub = !isPrivatePath(ctx, dest0.path)
                val part = when {
                    job.from != null -> File(dest0.parentFile, ".${dest0.name}.move.part")
                    pub -> File(dest0.parentFile, ".${dest0.name}.${w.item.modified}.part")
                    else -> File(dest0.parentFile, "${dest0.name}.${w.item.modified}.part")
                }
                if (job.from == null) {
                    // Versão antiga (ou nome antigo) desta cópia.
                    if (pub) deleteParts(dest0, part) else dest0.parentFile?.listFiles()?.forEach { if (it != part) it.deleteRecursively() }
                }
                current = part
                val fsig = CancellationSignal()
                fileSig = fsig
                currentPin = w.pin.id
                val entry = Transfers.begin(Transfers.OFFLINE, if (w.pin.isLocked) "" else w.item.name, w.item.size).apply { tag = w.pin.id }
                var skip = false
                try {
                    if (job.from != null) {
                        copyResumable(job.from, part, sig, fsig, entry)
                    } else if (w.item.size == 0L) {
                        part.writeBytes(ByteArray(0))
                    } else {
                        fetch(ctx, w.item, part, sig, fsig, entry)
                    }
                    // Apareceu no lugar um arquivo que não é do Index: outro nome, sem sobrescrever.
                    val ownBefore = old[w.item.id]?.takeIf { it.size >= 0 }?.path
                    var dest = dest0
                    if (dest.exists() && dest.path != ownBefore) dest = freeName(dest0.parentFile!!, if (w.pin.isLocked) lockedName(w.item) else safeName(w.item.name))
                    if (!part.renameTo(dest)) throw java.io.IOException("não foi possível salvar o arquivo")
                    if (job.from != null) {
                        job.from.delete()
                        scan.add(job.from.path)
                        if (isPrivatePath(ctx, job.from.path)) job.from.parentFile?.delete() else pruneEmpty(ctx, job.from.parentFile)
                    } else {
                        fresh.add(w.item.id)
                    }
                    scan.add(dest.path)
                    db.update("drive_offline", ContentValues(5).apply {
                        put("local_size", dest.length())
                        put("local_path", dest.path)
                        put("local_mtime", dest.lastModified())
                        if (job.from == null) {
                            put("local_modified", w.item.modified)
                            put("local_md5", w.item.md5.orEmpty())
                        }
                    }, "file_id=?", arrayOf(w.item.id))
                    synchronized(this) {
                        marked = marked + w.item.id
                        paths = paths + (w.item.id to dest.path)
                    }
                } catch (e: OperationCanceledException) {
                    // Pausa só desta pasta: guarda a parte e segue com as outras.
                    if (sig.isCanceled || !fsig.isCanceled) throw e
                    skip = true
                } catch (e: Exception) {
                    if (e is AuthRequired) throw e
                    Log.w(TAG, if (job.from != null) "offline: mover falhou" else "offline: download falhou", e)
                    // A parte fica: a próxima sincronização continua dela.
                    result = RESULT_FAILED
                } finally {
                    Transfers.end(entry)
                    fileSig = null
                    currentPin = null
                }
                current = null
                bytesDone += w.item.size.coerceAtLeast(0)
                status = Status(true, i + 1, queue.size, RESULT_NONE, bytesTotal)
                if (!skip) OfflineService.progress(ctx, i + 1, queue.size)
                if (scan.size >= 20) {
                    mediaScan(ctx, scan)
                    scan.clear()
                }
                changed()
            }
        } finally {
            current = null
            mediaScan(ctx, scan)
            if (fresh.isNotEmpty() || gone.isNotEmpty()) rescanMusic(ctx, fresh + gone)
        }
        return result
    }

    /**
     * Pastas públicas de [pins] nos dois sentidos: o que foi mudado por fora do Index vai para o
     * Drive antes de planejar a sincronização (que passa a ver esses arquivos como cópias em dia):
     * - arquivo novo: sobe para a pasta correspondente (subpastas novas são criadas no Drive);
     * - renomeado ou movido (mesmo tamanho e data de uma cópia que sumiu): renomeia/move no Drive;
     * - apagado: vai para a lixeira do Drive (30 dias para recuperar); pasta apagada também;
     * - alterado só no aparelho: vira nova versão do mesmo arquivo no Drive;
     * - mudou também no Drive desde a última sincronização: o Drive ganha. Alterado dos dois lados,
     *   o do aparelho sobe como "nome (conflito)"; apagado ou renomeado aqui, o do Drive volta.
     * Pasta indisponível (armazenamento não montado, sem permissão): nada é apagado. Arquivos
     * ocultos e os mexidos há menos de 1 minuto (ainda sendo copiados) ficam para a próxima vez.
     * false = algo falhou.
     */
    private fun sendUp(
        ctx: Context, pins: List<Pin>, want: LinkedHashMap<String, Want>, old: HashMap<String, Old>,
        relIds: HashMap<String, HashMap<String, String>>, dirs: LinkedHashMap<String, String>, dirParent: HashMap<String, String>,
        sig: CancellationSignal,
    ): Boolean {
        var ok = true
        val byPath = HashMap<String, String>()
        for ((id, o) in old) if (o.path.isNotEmpty()) byPath[o.path.lowercase()] = id
        val recent = System.currentTimeMillis() - 60_000L

        /** O Drive mudou o arquivo desde a cópia (aí o Drive ganha). */
        fun driveChanged(o: Old, w: Want) =
            if (o.md5.isNotEmpty() && w.item.md5 != null) !o.md5.equals(w.item.md5, ignoreCase = true) else w.item.modified > o.modified

        fun relOf(root: File, f: File) = f.relativeTo(root).invariantSeparatorsPath.let { if (it == ".") "" else it }

        /** Roda [op] guardando a falha (para, só se cancelado ou sem conta). */
        fun attempt(what: String, op: () -> Unit) {
            try {
                op()
            } catch (e: java.util.concurrent.CancellationException) {
                throw OperationCanceledException()
            } catch (e: OperationCanceledException) {
                throw e
            } catch (e: Exception) {
                if (e is AuthRequired) throw e
                Log.w(TAG, "offline: $what falhou", e)
                ok = false
            }
        }

        for (p in pins) {
            if (p.id in Prefs.get(ctx).driveOfflinePaused) continue
            val root = File(p.dest)
            // Pasta fora do ar: não dá para saber o que foi apagado de verdade.
            val list = root.listFiles()
            if (!root.isDirectory || list == null || Environment.getExternalStorageState(root) != Environment.MEDIA_MOUNTED) continue
            val ids = relIds[p.id] ?: continue
            val files = root.walkTopDown()
                .onEnter { it == root || !it.name.startsWith(".") }
                .filter { it.isFile && !it.name.startsWith(".") && !it.name.endsWith(".part") }
                .toList()
            val present = files.mapTo(HashSet()) { it.path.lowercase() }
            // Cópias do Index desta pasta que sumiram do lugar (apagadas, renomeadas ou movidas por fora).
            val missing = want.values.filter { w ->
                if (w.pin.id != p.id) return@filter false
                val o = old[w.item.id] ?: return@filter false
                o.size >= 0 && o.path.isNotEmpty() && inside(o.path, root.path) && o.path.lowercase() !in present
            }
            // Arquivos que o Index não conhece (novos, ou o destino de uma renomeação).
            val unknown = files.filter { f ->
                val id = byPath[f.path.lowercase()]
                id == null || (old[id]?.size ?: -1L) < 0
            }.toMutableList()

            // Subpastas que tinham cópias do Index (só essas contam como "apagadas por fora" ao sumir;
            // pasta vazia no Drive nunca é criada aqui).
            val hadLocal = ids.keys.filter { rel ->
                rel.isNotEmpty() && old.values.any { it.size >= 0 && it.path.isNotEmpty() && inside(it.path, File(root, rel).path) }
            }.toSet()

            // 1. Renomeado ou movido: o arquivo novo tem o mesmo tamanho e data da cópia que sumiu.
            for (w in missing.toList()) {
                sig.throwIfCanceled()
                val o = old[w.item.id]!!
                val hits = unknown.filter { it.length() == o.size && it.lastModified() == o.mtime }
                if (hits.size != 1 || driveChanged(o, w)) continue
                val f = hits[0]
                attempt("renomear no Drive") {
                    val rel = relOf(root, f.parentFile!!)
                    val folder = ensureFolder(ctx, p, rel, ids, dirs, dirParent)
                    val moved = if (folder == w.parent) DriveApi.rename(ctx, w.item.id, f.name) else DriveApi.move(ctx, w.item.id, w.parent, folder, f.name)
                    want[w.item.id] = Want(moved, p, folder, rel)
                    old[w.item.id] = Old(f.path, f.length(), f.lastModified(), moved.modified, o.md5.ifEmpty { moved.md5.orEmpty() })
                    byPath.remove(o.path.lowercase())
                    byPath[f.path.lowercase()] = w.item.id
                    unknown.remove(f)
                    Log.i(TAG, "offline: renomeado/movido por fora, aplicado no Drive")
                }
            }

            // 2. Apagado: lixeira do Drive (se o Drive não mudou desde a cópia).
            for (w in missing) {
                sig.throwIfCanceled()
                val o = old[w.item.id] ?: continue
                if (o.path.lowercase() in present || File(o.path).exists() || driveChanged(o, w)) continue
                attempt("apagar no Drive") {
                    DriveApi.trash(ctx, w.item.id)
                    want.remove(w.item.id)
                    old.remove(w.item.id)
                    byPath.remove(o.path.lowercase())
                    Log.i(TAG, "offline: apagado por fora, enviado à lixeira do Drive")
                }
            }

            // 3. Pastas apagadas por fora (só as que ficaram sem nada do Drive dentro): lixeira do Drive.
            for (rel in ids.keys.filter { it.isNotEmpty() }.sortedBy { it.length }) {
                val local = File(root, rel)
                if (rel !in hadLocal || local.exists()) continue
                val parentRel = rel.substringBeforeLast('/', "")
                if (parentRel.isNotEmpty() && !File(root, parentRel).exists()) continue // a de cima já cuida
                val folderId = ids[rel] ?: continue
                val inUse = want.values.any { it.pin.id == p.id && (it.rel.lowercase() == rel || it.rel.lowercase().startsWith("$rel/")) }
                if (inUse) continue
                attempt("apagar pasta no Drive") {
                    DriveApi.trash(ctx, folderId)
                    val gone = ids.filterKeys { it == rel || it.startsWith("$rel/") }.values.toSet()
                    ids.keys.removeAll { it == rel || it.startsWith("$rel/") }
                    gone.forEach { dirs.remove(it); dirParent.remove(it) }
                    Log.i(TAG, "offline: pasta apagada por fora, enviada à lixeira do Drive")
                }
            }

            // 4. Alterados por fora e arquivos novos.
            for (f in files) {
                sig.throwIfCanceled()
                if (p.id in Prefs.get(ctx).driveOfflinePaused) break
                if (!f.exists() || f.lastModified() > recent) continue
                val rel = relOf(root, f.parentFile!!)
                val id = byPath[f.path.lowercase()]
                val o = id?.let { old[it] }
                attempt("envio ao Drive") {
                    if (id != null && o != null && o.size >= 0) {
                        // Cópia do Index: só sobe se foi mudada por fora.
                        val w = want[id] ?: return@attempt
                        val changed = f.length() != o.size || (o.mtime > 0 && f.lastModified() != o.mtime)
                        if (!changed) return@attempt
                        if (!driveChanged(o, w)) {
                            val up = put(ctx, f, sig) { onBytes -> f.inputStream().use { DriveApi.updateContent(ctx, id, mimeOf(f), f.length(), it, onBytes) } }
                            want[id] = Want(up, p, w.parent, w.rel)
                            old[id] = Old(f.path, f.length(), f.lastModified(), up.modified, up.md5.orEmpty())
                            Log.i(TAG, "offline: alteração local enviada ao Drive")
                        } else {
                            // Mudou dos dois lados: o do aparelho sobe com outro nome; o do Drive volta a ser baixado.
                            val (stem, ext) = split(f.name)
                            val conflict = freeName(f.parentFile!!, "$stem (conflito)$ext")
                            if (!f.renameTo(conflict)) return@attempt
                            val up = put(ctx, conflict, sig) { onBytes ->
                                conflict.inputStream().use { DriveApi.upload(ctx, w.parent, conflict.name, mimeOf(conflict), conflict.length(), it, { sig.isCanceled }, onBytes) }
                            }
                            want[up.id] = Want(up, p, w.parent, w.rel)
                            old[up.id] = Old(conflict.path, conflict.length(), conflict.lastModified(), up.modified, up.md5.orEmpty())
                            byPath[conflict.path.lowercase()] = up.id
                            Log.i(TAG, "offline: conflito, as duas versões ficam")
                        }
                        return@attempt
                    }
                    if (f !in unknown) return@attempt
                    // Arquivo novo (colocado por fora): sobe para a pasta correspondente no Drive.
                    val folder = ensureFolder(ctx, p, rel, ids, dirs, dirParent)
                    // Já existe lá com o mesmo nome e tamanho (cópia baixada sem registro, ou o
                    // mesmo arquivo copiado por fora): adota, sem enviar de novo.
                    val same = want.values.firstOrNull {
                        it.parent == folder && it.item.name.equals(f.name, ignoreCase = true) && it.item.size == f.length() &&
                            (old[it.item.id]?.size ?: -1L) < 0
                    }
                    if (same != null) {
                        old[same.item.id] = Old(f.path, f.length(), f.lastModified(), same.item.modified, same.item.md5.orEmpty())
                        byPath[f.path.lowercase()] = same.item.id
                        return@attempt
                    }
                    val up = put(ctx, f, sig) { onBytes ->
                        f.inputStream().use { DriveApi.upload(ctx, folder, f.name, mimeOf(f), f.length(), it, { sig.isCanceled }, onBytes) }
                    }
                    want[up.id] = Want(up, p, folder, rel)
                    old[up.id] = Old(f.path, f.length(), f.lastModified(), up.modified, up.md5.orEmpty())
                    byPath[f.path.lowercase()] = up.id
                    Log.i(TAG, "offline: arquivo novo enviado ao Drive")
                }
            }
        }
        return ok
    }

    /** Envio com o andamento no gerenciador de downloads (velocidade de envio). */
    private fun put(ctx: Context, f: File, sig: CancellationSignal, send: ((Long) -> Unit) -> FileItem): FileItem {
        sig.throwIfCanceled()
        val entry = Transfers.begin(Transfers.UPLOAD, f.name, f.length())
        try {
            var last = 0L
            return send { n ->
                entry.add(n - last)
                last = n
            }
        } finally {
            Transfers.end(entry)
        }
    }

    /** Pasta no Drive para a subpasta local [rel] da marcação [p], criando as que faltam. */
    private fun ensureFolder(
        ctx: Context, p: Pin, rel: String, ids: HashMap<String, String>,
        dirs: LinkedHashMap<String, String>, dirParent: HashMap<String, String>,
    ): String {
        ids[rel.lowercase()]?.let { return it }
        var cur = ""
        var id = ids[""] ?: p.id
        for (seg in rel.split('/').filter { it.isNotEmpty() }) {
            cur = if (cur.isEmpty()) seg else "$cur/$seg"
            val known = ids[cur.lowercase()]
            if (known != null) {
                id = known
                continue
            }
            val made = DriveApi.createFolder(ctx, id, seg)
            dirs[made.id] = p.id
            dirParent[made.id] = id
            ids[cur.lowercase()] = made.id
            id = made.id
            Log.i(TAG, "offline: subpasta nova criada no Drive")
        }
        return id
    }

    private fun mimeOf(f: File): String =
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream"

    /** Espaço livre no volume de [f] (ou da pasta existente mais próxima acima). */
    private fun freeSpace(f: File?): Long {
        var d = f
        while (d != null && !d.exists()) d = d.parentFile
        return d?.usableSpace ?: 0L
    }

    /** [name] é [base] ou [base] com sufixo " (n)" antes da extensão. */
    private fun matchesBase(name: String, base: String): Boolean {
        if (name.equals(base, ignoreCase = true)) return true
        val (stem, ext) = split(base)
        return Regex("^" + Regex.escape(stem) + " \\((\\d+)\\)" + Regex.escape(ext) + "$", RegexOption.IGNORE_CASE).matches(name)
    }

    private fun split(base: String): Pair<String, String> {
        val dot = base.lastIndexOf('.')
        return if (dot > 0) base.substring(0, dot) to base.substring(dot) else base to ""
    }

    private fun suffixed(base: String, n: Int): String {
        if (n <= 1) return base
        val (stem, ext) = split(base)
        return "$stem ($n)$ext"
    }

    private fun freeName(d: File, base: String): File {
        var n = 1
        while (true) {
            val f = File(d, suffixed(base, n++))
            if (!f.exists()) return f
        }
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

    private fun row(
        id: String, pin: String, dir: Boolean, size: Long, modified: Long, parent: String, driveSize: Long, md5: String = "",
        path: String = "", mtime: Long = 0,
    ) = ContentValues(10).apply {
        put("local_md5", md5)
        put("file_id", id)
        put("pin_id", pin)
        put("is_dir", if (dir) 1 else 0)
        put("local_size", size)
        put("local_modified", modified)
        put("parent", parent)
        put("size", driveSize)
        put("local_path", path)
        put("local_mtime", mtime)
    }

    /**
     * Copia [from] para [part] continuando do que já houver (cópia interrompida). Respeita o
     * cancelamento ([sig]) e a pausa da pasta ([fsig]).
     */
    private fun copyResumable(from: File, part: File, sig: CancellationSignal, fsig: CancellationSignal, entry: Transfers.Entry) {
        val size = from.length()
        var at = part.length()
        if (at > size) {
            part.delete()
            at = 0
        }
        entry.set(at)
        java.io.RandomAccessFile(from, "r").use { input ->
            input.seek(at)
            java.io.FileOutputStream(part, at > 0).use { out ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    sig.throwIfCanceled()
                    fsig.throwIfCanceled()
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    entry.add(n.toLong())
                }
                out.fd.sync()
            }
        }
        if (part.length() != size) throw java.io.IOException("cópia incompleta")
        runCatching { part.setLastModified(from.lastModified()) }
    }

    /**
     * Baixa para [part] continuando do que já houver (Range). [sig] cancela a sincronização;
     * [fsig], só este arquivo (pausa da pasta). Quem chama renomeia para o nome real no fim.
     */
    private fun fetch(ctx: Context, item: FileItem, part: File, sig: CancellationSignal, fsig: CancellationSignal, entry: Transfers.Entry) {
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

    /** Nome da cópia de um arquivo de pasta bloqueada: só a extensão (o nome real fica no índice cifrado). */
    private fun lockedName(item: FileItem): String {
        val ext = item.name.substringAfterLast('.', "").lowercase().filter { it.isLetterOrDigit() }.take(8)
        return if (ext.isEmpty()) "arquivo" else "arquivo.$ext"
    }

    private fun safeName(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\u0000]"), "_").trim().trimStart('.').take(120).ifEmpty { "arquivo" }
}
