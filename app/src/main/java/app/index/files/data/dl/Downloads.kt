package app.index.files.data.dl

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import app.index.files.CrashGuard
import app.index.files.R
import app.index.files.data.FileItem
import app.index.files.data.FileSource
import app.index.files.data.Roots
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Gerenciador de downloads: fila com limite de downloads simultâneos, downloads por link (em
 * partes) e torrents/magnet. Cada download baixa numa pasta do app e, pronto, vai para a pasta
 * escolhida (Download do Android ou uma pasta do Index, inclusive do Drive).
 */
object Downloads {
    private const val TAG = "Downloads"

    const val KIND_HTTP = 0
    const val KIND_TORRENT = 1

    const val QUEUED = 0
    const val RUNNING = 1
    const val PAUSED = 2
    const val DONE = 3
    const val FAILED = 4
    const val SAVING = 5

    /** Destino "pasta Download do Android" (fora das pastas do Index). */
    const val DEST_ANDROID = -100L

    const val ON_NOTIFY = 0
    const val ON_OPEN = 1
    const val ON_FOLDER = 2
    const val ON_NOTHING = 3

    /** Andamento ao vivo (a tela e a notificação leem daqui; o banco é salvo a cada poucos segundos). */
    class Live {
        @Volatile var done = 0L
        @Volatile var size = -1L
        @Volatile var speed = 0L
        /** Torrent: envio para os outros pares (bytes/s). */
        @Volatile var up = 0L
        @Volatile var peers = -1
        @Volatile var checking = false
        @Volatile var metadata = true
        @Volatile var saving = false
    }

    private class Running(val http: HttpGet?, val torrent: Torrents.Job?) {
        @Volatile var stopped = false
        @Volatile var removed = false
        var lastBytes = 0L
        var ticks = 0
        fun bytes() = http?.downloaded ?: torrent?.done ?: 0L
        fun stop() {
            stopped = true
            http?.stop()
            torrent?.stop()
        }
    }

    private val live = ConcurrentHashMap<Long, Live>()
    private val running = ConcurrentHashMap<Long, Running>()
    private val queue = Executors.newSingleThreadExecutor { Thread(it, "dl-queue") }
    private val ticker = Executors.newSingleThreadScheduledExecutor { Thread(it, "dl-tick") }
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var appRef: Context? = null
    @Volatile private var restored = false

    init {
        ticker.scheduleWithFixedDelay({ runCatching { tick() } }, 1, 1, TimeUnit.SECONDS)
    }

    fun live(id: Long): Live? = live[id]
    val activeCount get() = running.size
    fun isRunning(id: Long) = running.containsKey(id)

    /** Soma do que está baixando agora (para a notificação). */
    fun totals(): Triple<Long, Long, Long> {
        var done = 0L
        var size = 0L
        var speed = 0L
        for ((id, _) in running) {
            val l = live[id] ?: continue
            done += l.done
            if (l.size > 0) size += l.size
            speed += l.speed
        }
        return Triple(done, size, speed)
    }

    /** Envio somado dos torrents (bytes/s). */
    fun upTotal(): Long {
        var up = 0L
        for ((id, _) in running) up += live[id]?.up ?: 0L
        return up
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() = main.post { listeners.forEach { runCatching { it() } } }

    // ---- Preferências ----

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("downloads", Context.MODE_PRIVATE)

    /** Teto de segurança para o valor livre (cada download ainda pode abrir até 16 partes). */
    const val MAX_ACTIVE = 50

    fun maxActive(ctx: Context) = prefs(ctx).getInt("max", 3).coerceIn(1, MAX_ACTIVE)
    fun setMaxActive(ctx: Context, n: Int) {
        prefs(ctx).edit().putInt("max", n.coerceIn(1, MAX_ACTIVE)).apply()
        kick(ctx)
    }

    fun parts(ctx: Context) = prefs(ctx).getInt("parts", 4).coerceIn(1, 16)
    fun setParts(ctx: Context, n: Int) = prefs(ctx).edit().putInt("parts", n.coerceIn(1, 16)).apply()

    fun onDone(ctx: Context) = prefs(ctx).getInt("on_done", ON_NOTIFY).coerceIn(ON_NOTIFY, ON_NOTHING)
    fun setOnDone(ctx: Context, v: Int) = prefs(ctx).edit().putInt("on_done", v).apply()

    /** [vault]: id da pasta bloqueada de destino (o caminho fica dentro dela). */
    class Dest(val root: Long, val ids: String, val names: String, val vault: String? = null)

    fun dest(ctx: Context): Dest {
        val p = prefs(ctx)
        return Dest(p.getLong("dest_root", DEST_ANDROID), p.getString("dest_ids", "").orEmpty(), p.getString("dest_names", "").orEmpty())
    }

    fun setDest(ctx: Context, d: Dest) = prefs(ctx).edit()
        .putLong("dest_root", d.root).putString("dest_ids", d.ids).putString("dest_names", d.names).apply()

    fun destLabel(ctx: Context, root: Long, names: String) =
        if (root == DEST_ANDROID) ctx.getString(R.string.dl_dest_android) else names.replace("\n", " › ")

    fun onDoneLabels(ctx: Context) = arrayOf(
        ctx.getString(R.string.dl_on_notify),
        ctx.getString(R.string.dl_on_open),
        ctx.getString(R.string.dl_on_folder),
        ctx.getString(R.string.dl_on_nothing),
    )

    // ---- Fila ----

    /**
     * Pasta de trabalho do download (partes e arquivos do torrent até ficar pronto). Fica no
     * armazenamento interno do app: em "Android/data" passa pelo FUSE do sistema, que não aguentou
     * a escrita do torrent (o serviço de mídia caiu e levou o app junto).
     */
    fun staging(ctx: Context, id: Long): File = File(ctx.noBackupFilesDir, "downloads/$id")

    fun isTorrentSrc(src: String) = src.startsWith("magnet:", true) || (src.startsWith("/") && src.endsWith(".torrent", true))

    /** Novo download (fora da main thread). [src]: link http(s), magnet ou caminho de .torrent do app. */
    fun add(ctx: Context, src: String, dest: Dest, onDone: Int): Long {
        val app = ctx.applicationContext
        val torrent = isTorrentSrc(src)
        val name = if (torrent) Torrents.nameOf(src) else ""
        val id = DlStore(app).insert(
            if (torrent) KIND_TORRENT else KIND_HTTP, src, name, dest.root, dest.ids, dest.names, parts(app), onDone,
        )
        changed()
        kick(app)
        return id
    }

    /** Ao abrir o app: os que estavam baixando voltam a baixar. */
    fun restore(ctx: Context) {
        if (restored) return
        restored = true
        val app = ctx.applicationContext
        queue.execute {
            // Pasta de trabalho antiga (v0.30 em teste, em Android/data): não é mais usada.
            runCatching { app.getExternalFilesDir(null)?.let { File(it, "downloads").deleteRecursively() } }
            runCatching { DlStore(app).requeueInterrupted() }
            kick(app)
        }
    }

    fun pause(ctx: Context, id: Long) {
        val app = ctx.applicationContext
        running[id]?.stop()
        queue.execute {
            val s = DlStore(app)
            val d = s.get(id) ?: return@execute
            if (d.state == QUEUED || d.state == RUNNING) s.setState(id, PAUSED)
            saveDone(s, id)
            changed()
        }
    }

    fun resume(ctx: Context, id: Long) {
        val app = ctx.applicationContext
        queue.execute {
            val s = DlStore(app)
            val d = s.get(id) ?: return@execute
            if (d.state == PAUSED || d.state == FAILED) s.setState(id, QUEUED)
            kick(app)
        }
    }

    fun pauseAll(ctx: Context) {
        val app = ctx.applicationContext
        running.values.forEach { it.stop() }
        queue.execute {
            val s = DlStore(app)
            s.all().filter { it.state == QUEUED || it.state == RUNNING }.forEach {
                s.setState(it.id, PAUSED)
                saveDone(s, it.id)
            }
            changed()
            DownloadService.update(app)
        }
    }

    fun resumeAll(ctx: Context) {
        val app = ctx.applicationContext
        queue.execute {
            val s = DlStore(app)
            s.all().filter { it.state == PAUSED }.forEach { s.setState(it.id, QUEUED) }
            kick(app)
        }
    }

    /** Tira da lista; [deleteFile] também apaga o arquivo pronto (Download do Android ou pasta local). */
    fun remove(ctx: Context, id: Long, deleteFile: Boolean, done: (Boolean) -> Unit = {}) {
        val app = ctx.applicationContext
        running[id]?.let {
            it.removed = true
            it.stop()
        }
        queue.execute {
            val s = DlStore(app)
            val d = s.get(id)
            var ok = true
            if (d != null && deleteFile && d.state == DONE) ok = runCatching { deleteResult(app, d) }.getOrDefault(false)
            s.delete(id)
            live.remove(id)
            if (!running.containsKey(id)) staging(app, id).deleteRecursively()
            DownloadService.clearResult(app, id)
            changed()
            main.post { done(ok) }
        }
    }

    fun kick(ctx: Context) {
        val app = ctx.applicationContext
        appRef = app
        queue.execute {
            try {
                val s = DlStore(app)
                val max = maxActive(app)
                for (d in s.all().filter { it.state == QUEUED }.sortedBy { it.created }) {
                    if (running.size >= max) break
                    if (running.containsKey(d.id)) continue
                    start(app, s, d)
                }
            } catch (e: Exception) {
                Log.w(TAG, "fila", e)
            }
            DownloadService.update(app)
            changed()
        }
    }

    private fun start(app: Context, s: DlStore, d: Dl) {
        val dir = staging(app, d.id)
        val r = if (d.isTorrent) Running(null, Torrents.Job(d, dir)) else Running(HttpGet(s, d, dir), null)
        val lv = Live().also {
            it.done = d.done
            it.size = d.size
            it.metadata = !d.isTorrent || d.size > 0
        }
        r.lastBytes = d.done
        live[d.id] = lv
        running[d.id] = r
        s.setState(d.id, RUNNING)
        Thread({ work(app, d, r, lv, dir) }, "dl-${d.id}").start()
    }

    private fun work(app: Context, d: Dl, r: Running, lv: Live, dir: File) {
        val s = DlStore(app)
        var mime = d.mime
        var name = d.name
        try {
            val out: File? = if (r.http != null) {
                r.http.run { n, size, m ->
                    name = n
                    mime = m
                    lv.size = size
                    s.update(d.id, ContentValues(3).apply {
                        put("name", n)
                        put("size", size)
                        put("mime", m)
                    })
                    changed()
                }?.file
            } else {
                r.torrent!!.run { n ->
                    if (n.isNotEmpty() && n != name) {
                        name = n
                        s.update(d.id, ContentValues(1).apply { put("name", n) })
                        changed()
                    }
                }
            }
            if (out == null || r.stopped) return
            // Pronto: vai para a pasta escolhida.
            s.setState(d.id, SAVING)
            lv.saving = true
            lv.done = 0
            lv.size = sizeOf(out)
            changed()
            val cur = s.get(d.id) ?: return
            val result = deliver(app, cur, out, mime, lv) { r.removed }
            if (r.removed) return
            val total = lv.size
            s.update(d.id, ContentValues(5).apply {
                put("state", DONE)
                put("done", total)
                put("size", total)
                put("finished", System.currentTimeMillis())
                put("result", result)
                put("error", "")
            })
            dir.deleteRecursively()
            s.get(d.id)?.let { finished(app, it) }
        } catch (e: Throwable) {
            if (r.stopped) return
            Log.w(TAG, "download ${d.id}", e)
            val msg = errorText(app, e)
            runCatching {
                saveDone(s, d.id)
                s.setState(d.id, FAILED, msg)
            }
            if (s.get(d.id) != null) DownloadService.failed(app, d.id)
        } finally {
            running.remove(d.id)
            lv.speed = 0
            lv.saving = false
            if (r.removed) {
                live.remove(d.id)
                dir.deleteRecursively()
            }
            changed()
            kick(app)
        }
    }

    fun errorText(ctx: Context, e: Throwable): String = when {
        e is HttpGet.HttpError && e.code == 404 -> ctx.getString(R.string.dl_err_404)
        e is HttpGet.HttpError && (e.code == 401 || e.code == 403) -> ctx.getString(R.string.dl_err_denied)
        e is HttpGet.HttpError -> ctx.getString(R.string.dl_err_http, e.code)
        e is java.net.MalformedURLException -> ctx.getString(R.string.dl_err_link)
        e is DlError -> e.message.orEmpty()
        else -> CrashGuard.explain(ctx, e)
    }

    /** Erro já explicado para o usuário. */
    class DlError(msg: String) : IOException(msg)

    private fun saveDone(s: DlStore, id: Long) {
        val l = live[id] ?: return
        if (l.saving) return
        s.update(id, ContentValues(2).apply {
            put("done", l.done)
            put("size", l.size)
        })
    }

    /** A cada segundo: velocidade, bytes e (a cada 3 s) o banco. */
    private fun tick() {
        if (running.isEmpty()) return
        val app = appRef ?: return
        val s = DlStore(app)
        for ((id, r) in running) {
            val l = live[id] ?: continue
            if (l.saving) continue
            val t = r.torrent
            if (t != null) {
                l.done = t.done
                l.size = t.size
                l.speed = t.speed
                l.up = t.up
                l.peers = t.peers
                l.checking = t.checking
                l.metadata = t.metadata
            } else {
                val b = r.bytes()
                val delta = (b - r.lastBytes).coerceAtLeast(0)
                r.lastBytes = b
                l.speed = if (l.speed == 0L) delta else (l.speed * 6 + delta * 4) / 10
                l.done = b
                r.http?.size?.let { if (it > 0) l.size = it }
            }
            if (++r.ticks % 3 == 0) runCatching { saveDone(s, id) }
        }
        changed()
        DownloadService.refresh(app)
    }

    // ---- Entrega na pasta escolhida ----

    private fun sizeOf(f: File): Long = if (f.isDirectory) f.walkTopDown().filter { it.isFile }.sumOf { it.length() } else f.length()

    private fun mimeOf(name: String, hint: String = ""): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: hint.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: "application/octet-stream"
    }

    private fun deliver(app: Context, d: Dl, out: File, mime: String, lv: Live, cancelled: () -> Boolean): String {
        if (d.destRoot == DEST_ANDROID) return toAndroid(app, out, mime, lv, cancelled)
        val root = Roots.get(app, d.destRoot) ?: throw DlError(app.getString(R.string.dl_err_dest))
        val src = Roots.source(app, root)
        val parent = d.destIds.split("\n").lastOrNull { it.isNotEmpty() } ?: root.docId
        var base = 0L
        fun put(f: File, parentId: String): FileItem {
            if (cancelled()) throw IOException("cancelado")
            val taken = runCatching { src.listChildren(parentId).map { it.name.lowercase() }.toHashSet() }.getOrDefault(hashSetOf())
            val name = uniqueName(f.name, taken)
            if (f.isDirectory) {
                val folder = src.createFolder(parentId, name)
                f.listFiles()?.sortedBy { it.name }?.forEach { put(it, folder.id) }
                return folder
            }
            val start = base
            val item = FileInputStream(f).use { input ->
                src.write(parentId, name, mimeOf(f.name, if (f === out) mime else ""), f.length(), input, cancelled) { lv.done = start + it }
            }
            base += f.length()
            lv.done = base
            return item
        }
        val item = put(out, parent)
        return JSONObject()
            .put("t", "root")
            .put("id", item.id)
            .put("name", item.name)
            .put("mime", item.mime)
            .put("size", item.size)
            .put("dir", item.isDir)
            .toString()
    }

    private fun uniqueName(name: String, taken: Set<String>): String {
        if (name.lowercase() !in taken) return name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while ("$base ($i)$ext".lowercase() in taken) i++
        return "$base ($i)$ext"
    }

    private fun toAndroid(app: Context, out: File, mime: String, lv: Live, cancelled: () -> Boolean): String {
        if (Build.VERSION.SDK_INT >= 29) {
            var base = 0L
            var first: android.net.Uri? = null
            fun put(f: File, rel: String) {
                if (cancelled()) throw IOException("cancelado")
                if (f.isDirectory) {
                    f.listFiles()?.sortedBy { it.name }?.forEach { put(it, "$rel${f.name}/") }
                    return
                }
                val cr = app.contentResolver
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(f.name, if (f === out) mime else ""))
                    put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: throw IOException("MediaStore")
                try {
                    val start = base
                    cr.openOutputStream(uri)?.use { o ->
                        FileInputStream(f).use { i ->
                            val buf = ByteArray(256 * 1024)
                            var n: Int
                            var w = 0L
                            while (i.read(buf).also { n = it } >= 0) {
                                if (cancelled()) throw IOException("cancelado")
                                o.write(buf, 0, n)
                                w += n
                                lv.done = start + w
                            }
                        }
                    } ?: throw IOException("MediaStore")
                    cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                } catch (e: Throwable) {
                    runCatching { cr.delete(uri, null, null) }
                    throw e
                }
                base += f.length()
                if (first == null) first = uri
                f.delete()
            }
            put(out, Environment.DIRECTORY_DOWNLOADS + "/")
            return if (out.isDirectory) {
                JSONObject().put("t", "adir").put("name", out.name).put("dir", true).toString()
            } else {
                JSONObject().put("t", "ms").put("uri", first.toString()).put("name", out.name).put("mime", mimeOf(out.name, mime))
                    .put("size", lv.size).put("dir", false).toString()
            }
        }
        // Android 9 ou anterior: pasta Download pública (com a permissão) ou a do app.
        Roots.refreshLegacyFiles(app)
        val dir = if (Roots.legacyFiles) {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        } else {
            app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(app.filesDir, "Download")
        }
        dir.mkdirs()
        val target = HttpGet.unique(File(dir, out.name))
        if (!out.renameTo(target)) {
            out.copyRecursively(target, overwrite = false)
            out.deleteRecursively()
        }
        lv.done = lv.size
        val files = if (target.isDirectory) target.walkTopDown().filter { it.isFile }.map { it.path }.toList() else listOf(target.path)
        runCatching { MediaScannerConnection.scanFile(app, files.toTypedArray(), null, null) }
        return JSONObject().put("t", "file").put("path", target.path).put("name", target.name)
            .put("mime", if (target.isDirectory) "" else mimeOf(target.name, mime)).put("size", lv.size)
            .put("dir", target.isDirectory).toString()
    }

    private fun deleteResult(app: Context, d: Dl): Boolean {
        val j = JSONObject(d.result.ifEmpty { "{}" })
        return when (j.optString("t")) {
            "ms" -> app.contentResolver.delete(android.net.Uri.parse(j.getString("uri")), null, null) > 0
            "file" -> File(j.getString("path")).deleteRecursively()
            "root" -> {
                val root = Roots.get(app, d.destRoot) ?: return false
                val parent = d.destIds.split("\n").lastOrNull { it.isNotEmpty() } ?: root.docId
                val src: FileSource = Roots.source(app, root)
                src.delete(parent, FileItem(j.getString("id"), j.getString("name"), j.optString("mime"), j.optLong("size"), 0, j.optBoolean("dir")))
                true
            }
            else -> false
        }
    }

    private fun finished(app: Context, d: Dl) {
        when (d.onDone) {
            ON_NOTHING -> {}
            ON_OPEN, ON_FOLDER -> main.post {
                val act = DownloadsUiHook.front
                if (act != null) DownloadsUiHook.run(act, d, d.onDone == ON_FOLDER) else DownloadService.done(app, d)
            }
            else -> DownloadService.done(app, d)
        }
    }

    /** Ligação com a tela (definida pela MainActivity), para abrir o arquivo ao concluir. */
    object DownloadsUiHook {
        @Volatile var front: androidx.fragment.app.FragmentActivity? = null
        @Volatile var run: (androidx.fragment.app.FragmentActivity, Dl, Boolean) -> Unit = { _, _, _ -> }
    }
}
