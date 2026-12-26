package app.index.files.data

import android.app.AuthenticationRequiredException
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Point
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import android.util.LruCache
import android.webkit.MimeTypeMap
import app.index.files.R
import app.index.files.data.drive.DriveOffline
import app.index.files.data.drive.DriveSource
import app.index.files.data.drive.DriveStreamProvider
import app.index.files.security.AppLock
import app.index.files.security.Vault
import app.index.files.ui.PickFileActivity
import java.io.File
import java.io.FileNotFoundException
import java.text.Normalizer

/**
 * O Index como local no seletor de arquivos do Android (menu lateral ☰): as pastas adicionadas
 * (aparelho e Drive) podem ser escolhidas por outros apps, inclusive a pasta inteira
 * (ACTION_OPEN_DOCUMENT_TREE). O seletor em si continua sendo o do sistema: o Android não deixa trocar.
 *
 * Id do documento: "<raiz>/<passo>/<passo>…", o caminho da pasta do Index até o item. Cada passo é
 * "+nome" (armazenamento do aparelho: o id é o caminho) ou "=id" (Drive: ids sem relação entre si).
 * O caminho vem do outro app, então nunca é aceito sem conferir ([resolve]): um "=id" precisa mesmo
 * estar na pasta anterior, e um "+nome" não pode sair dela. Assim, quem recebeu uma pasta não
 * alcança nada fora dela.
 *
 * - Pastas bloqueadas (e o que há nelas) não existem aqui, nem para quem recebeu a pasta de cima.
 * - Com o bloqueio do app ligado, o seletor pede a autenticação antes de listar ([unlock]).
 * - Drive: só leitura. Outro app só saberia de uma falha de envio depois de fechar o arquivo.
 */
class IndexDocs : DocumentsProvider() {

    override fun onCreate() = true

    private val ctx get() = context!!

    /** Um item já conferido: [ids] = da raiz até ele. */
    private class Node(val docId: String, val root: Root, val src: FileSource, val ids: List<String>, val parentDoc: String?) {
        val id get() = ids.last()
        val isRoot get() = ids.size == 1
        val parentId get() = ids[ids.size - 2]
    }

    /** Com a identidade do próprio Index (senão valeriam as permissões de quem chamou) e só erros que atravessam o Binder. */
    private fun <T> own(block: () -> T): T {
        val token = Binder.clearCallingIdentity()
        try {
            return block()
        } catch (e: FileNotFoundException) {
            throw e
        } catch (e: SecurityException) {
            throw e
        } catch (e: Exception) {
            throw FileNotFoundException(e.message ?: e.javaClass.simpleName).apply { initCause(e) }
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    // ---- Consultas ----

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val c = MatrixCursor(projection ?: ROOT_COLS)
        if (!Prefs.get(ctx).systemPicker) return c
        c.newRow()
            .add(DocumentsContract.Root.COLUMN_ROOT_ID, TOP)
            .add(DocumentsContract.Root.COLUMN_DOCUMENT_ID, TOP)
            .add(DocumentsContract.Root.COLUMN_TITLE, "Index")
            .add(DocumentsContract.Root.COLUMN_SUMMARY, ctx.getString(R.string.docs_root_summary))
            .add(DocumentsContract.Root.COLUMN_ICON, R.drawable.ic_launcher)
            .add(DocumentsContract.Root.COLUMN_MIME_TYPES, "*/*")
            .add(
                DocumentsContract.Root.COLUMN_FLAGS,
                DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD or DocumentsContract.Root.FLAG_SUPPORTS_CREATE,
            )
        return c
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor = own {
        val c = MatrixCursor(projection ?: DOC_COLS)
        if (documentId == TOP) topRow(c)
        else {
            val n = resolve(documentId)
            row(c, documentId, itemOf(n), n.root, n.isRoot)
        }
        c
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        requireUnlocked()
        return own {
            val c = MatrixCursor(projection ?: DOC_COLS)
            c.setNotificationUri(ctx.contentResolver, childrenUri(parentDocumentId))
            if (parentDocumentId == TOP) {
                for (r in Roots.all(ctx)) if (!blocked(r, listOf(r.docId)) && Roots.checkAvailable(ctx, r)) {
                    row(c, r.id.toString(), rootItem(r), r, true)
                }
            } else {
                val n = resolve(parentDocumentId)
                try {
                    for (it in children(n.root, n.src, n.id)) {
                        if (it.isDir && blocked(n.root, listOf(it.id))) continue
                        row(c, childDoc(n.root, parentDocumentId, n.id, it.id), it, n.root, false)
                    }
                } catch (e: Exception) {
                    // Sem rede numa pasta do Drive nunca aberta: o seletor mostra a mensagem.
                    c.extras = Bundle().apply { putString(DocumentsContract.EXTRA_ERROR, ctx.getString(R.string.docs_list_failed)) }
                }
            }
            c
        }
    }

    override fun getDocumentType(documentId: String): String = own {
        if (documentId == TOP) Document.MIME_TYPE_DIR else itemOf(resolve(documentId)).let { if (it.isDir) Document.MIME_TYPE_DIR else it.mime }
    }

    /** Só pelo texto: o caminho de verdade é conferido em [resolve], que toda operação chama. */
    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        parentDocumentId == TOP || documentId == parentDocumentId || documentId.startsWith("$parentDocumentId/")

    override fun findDocumentPath(parentDocumentId: String?, childDocumentId: String): DocumentsContract.Path = own {
        val all = ArrayList<String>()
        if (childDocumentId != TOP) {
            resolve(childDocumentId)
            var d: String? = childDocumentId
            while (d != null) {
                all.add(0, d)
                d = if ('/' in d) d.substringBeforeLast('/') else null
            }
        }
        all.add(0, TOP)
        if (parentDocumentId == null) DocumentsContract.Path(TOP, all)
        else {
            val i = all.indexOf(parentDocumentId)
            if (i < 0) throw FileNotFoundException("fora da pasta")
            DocumentsContract.Path(null, all.subList(i, all.size))
        }
    }

    private fun topRow(c: MatrixCursor) {
        // A lista inteira do Index não pode ser entregue de uma vez, só uma pasta dela.
        val flags = if (Build.VERSION.SDK_INT >= 30) Document.FLAG_DIR_BLOCKS_OPEN_DOCUMENT_TREE else 0
        c.newRow()
            .add(Document.COLUMN_DOCUMENT_ID, TOP)
            .add(Document.COLUMN_DISPLAY_NAME, "Index")
            .add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR)
            .add(Document.COLUMN_FLAGS, flags)
    }

    private fun row(c: MatrixCursor, docId: String, it: FileItem, root: Root, isRoot: Boolean) {
        var flags = 0
        if (!root.isDrive && Roots.canWrite(ctx, root)) {
            flags = flags or if (it.isDir) Document.FLAG_DIR_SUPPORTS_CREATE else Document.FLAG_SUPPORTS_WRITE
            if (!isRoot) flags = flags or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
        }
        if (it.kind == FileItem.KIND_IMAGE || it.kind == FileItem.KIND_VIDEO) flags = flags or Document.FLAG_SUPPORTS_THUMBNAIL
        // Documentos Google não têm arquivo para ler.
        if (!it.isDir && DriveSource.isGoogleDoc(it)) flags = flags or Document.FLAG_VIRTUAL_DOCUMENT
        val r = c.newRow()
            .add(Document.COLUMN_DOCUMENT_ID, docId)
            .add(Document.COLUMN_DISPLAY_NAME, it.name)
            .add(Document.COLUMN_MIME_TYPE, if (it.isDir) Document.MIME_TYPE_DIR else it.mime)
            .add(Document.COLUMN_FLAGS, flags)
        if (!it.isDir) r.add(Document.COLUMN_SIZE, it.size)
        if (it.modified > 0) r.add(Document.COLUMN_LAST_MODIFIED, it.modified)
    }

    // ---- Conteúdo ----

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor = own {
        val n = resolve(documentId)
        val item = itemOf(n)
        if (item.isDir) throw FileNotFoundException("é uma pasta")
        val write = mode.any { it != 'r' }
        if (write && (n.root.isDrive || !Roots.canWrite(ctx, n.root))) throw FileNotFoundException("somente leitura")
        when {
            n.root.isDrive -> openDrive(item)
            n.root.isFile -> {
                val f = File(n.id)
                if (!write) ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
                else ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode), Handler(Looper.getMainLooper())) {
                    scan(f)
                    notifyParent(n)
                }
            }
            else -> ctx.contentResolver.openFileDescriptor(n.src.uriFor(item), mode, signal) ?: throw FileNotFoundException()
        }
    }

    private fun openDrive(item: FileItem): ParcelFileDescriptor {
        if (DriveSource.isGoogleDoc(item)) throw FileNotFoundException("documento Google")
        DriveOffline.localFile(ctx, item)?.let { return ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
        if (item.size <= 0) {
            val f = File(ctx.cacheDir, "vazio").apply { writeBytes(ByteArray(0)) }
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        return ctx.contentResolver.openFileDescriptor(DriveStreamProvider.uriFor(ctx, item), "r") ?: throw FileNotFoundException()
    }

    override fun openDocumentThumbnail(documentId: String, sizeHint: Point, signal: CancellationSignal?): AssetFileDescriptor {
        requireUnlocked()
        return own {
            val n = resolve(documentId)
            val b = n.src.loadThumbnail(itemOf(n), maxOf(sizeHint.x, sizeHint.y).coerceIn(96, 512), signal)
                ?: throw FileNotFoundException("sem miniatura")
            val pipe = ParcelFileDescriptor.createPipe()
            Thread({
                runCatching { ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) } }
            }, "docs-thumb").start()
            AssetFileDescriptor(pipe[0], 0, AssetFileDescriptor.UNKNOWN_LENGTH)
        }
    }

    // ---- Edição (só no aparelho) ----

    private fun writable(docId: String): Node = resolve(docId).also {
        if (it.root.isDrive || !Roots.canWrite(ctx, it.root)) throw FileNotFoundException("somente leitura")
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String = own {
        val n = writable(parentDocumentId)
        val dir = mimeType == Document.MIME_TYPE_DIR
        val name = freeName(n, if (dir) clean(displayName) else withExt(clean(displayName), mimeType))
        val item = if (dir) n.src.createFolder(n.id, name)
        else n.src.write(n.id, name, mimeType, 0, ByteArray(0).inputStream(), { false }, {})
        val doc = childDoc(n.root, parentDocumentId, n.id, item.id)
        changed(parentDocumentId)
        doc
    }

    override fun renameDocument(documentId: String, displayName: String): String = own {
        val n = writable(documentId)
        guard(n)
        val item = itemOf(n)
        val new = n.src.rename(n.parentId, item, clean(displayName))
        val doc = childDoc(n.root, n.parentDoc!!, n.parentId, new.id)
        changed(n.parentDoc)
        if (doc != documentId) revokeDocumentPermission(documentId)
        doc
    }

    override fun deleteDocument(documentId: String) = own {
        val n = writable(documentId)
        guard(n)
        n.src.delete(n.parentId, itemOf(n))
        revokeDocumentPermission(documentId)
        changed(n.parentDoc!!)
    }

    /** Não mexe na própria pasta do Index nem numa que leve junto uma pasta bloqueada. */
    private fun guard(n: Node) {
        if (n.isRoot) throw FileNotFoundException("pasta do Index")
        if (Vault.containsProtected(ctx, n.root.id, n.id)) throw FileNotFoundException("não permitido")
    }

    private fun clean(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim()
        .let { if (it.isEmpty() || it == "." || it == "..") "arquivo" else it }

    private fun withExt(name: String, mime: String): String {
        val map = MimeTypeMap.getSingleton()
        if (mime == "application/octet-stream" || map.getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) == mime) return name
        val ext = map.getExtensionFromMimeType(mime) ?: return name
        return "$name.$ext"
    }

    /** Pelo caminho, "nome (2).ext" se já existe; no SAF o próprio provedor faz isso. */
    private fun freeName(n: Node, name: String): String {
        if (!n.root.isFile || !File(n.id, name).exists()) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        var i = 2
        while (true) {
            val c = name.substring(0, dot) + " ($i)" + name.substring(dot)
            if (!File(n.id, c).exists()) return c
            i++
        }
    }

    private fun scan(f: File) = MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), null, null)

    private fun childrenUri(docId: String) = DocumentsContract.buildChildDocumentsUri(authority(ctx), docId)

    private fun changed(parentDoc: String) = ctx.contentResolver.notifyChange(childrenUri(parentDoc), null)

    private fun notifyParent(n: Node) = n.parentDoc?.let { changed(it) }

    // ---- Caminho → item ----

    private fun resolve(docId: String): Node {
        val parts = docId.split('/')
        val root = parts[0].toLongOrNull()?.takeIf { it > 0 }?.let { Roots.get(ctx, it) } ?: throw FileNotFoundException(docId)
        val src = Roots.source(ctx, root)
        val ids = arrayListOf(root.docId)
        for (p in parts.drop(1)) {
            val v = Uri.decode(p.drop(1))
            val id = when {
                p.startsWith("+") && pathLike(root) -> pathChild(ids.last(), v) ?: throw FileNotFoundException(docId)
                p.startsWith("=") -> {
                    if (find(root, src, ids.last(), v) == null) throw FileNotFoundException(docId)
                    v
                }
                else -> throw FileNotFoundException(docId)
            }
            ids.add(id)
        }
        // Mesma resposta de "não existe": não revela que há uma pasta bloqueada ali.
        if (blocked(root, ids)) throw FileNotFoundException(docId)
        return Node(docId, root, src, ids, if (parts.size > 1) docId.substringBeforeLast('/') else null)
    }

    private fun rootItem(r: Root) = FileItem(r.docId, r.alias, Document.MIME_TYPE_DIR, 0, 0, true)

    private fun itemOf(n: Node): FileItem {
        if (n.isRoot) return rootItem(n.root)
        if (n.root.isFile) {
            val f = File(n.id)
            if (!f.exists()) throw FileNotFoundException(n.docId)
            return FsSource.toItem(f)
        }
        if (n.src is LocalSource && pathLike(n.root)) return n.src.item(n.id)
        return find(n.root, n.src, n.parentId, n.id) ?: throw FileNotFoundException(n.docId)
    }

    /** O item [id] que está mesmo na pasta [parent]: visto há pouco, no índice ou listando agora. */
    private fun find(root: Root, src: FileSource, parent: String, id: String): FileItem? {
        val key = "${root.id}|$parent|$id"
        seen.get(key)?.let { return it }
        ListingCache(ctx).read(root.id, parent)?.firstOrNull { it.id == id }?.let {
            seen.put(key, it)
            return it
        }
        return children(root, src, parent).firstOrNull { it.id == id }
    }

    private fun children(root: Root, src: FileSource, id: String): List<FileItem> {
        if (!root.isDrive) return src.listChildren(id).also { if (!pathLike(root)) remember(root, id, it) }
        val key = "${root.id}|$id"
        listed.get(key)?.let { (at, l) -> if (SystemClock.elapsedRealtime() - at < LIST_TTL_MS) return l }
        val out = try {
            src.listChildren(id).also { listed.put(key, SystemClock.elapsedRealtime() to it) }
        } catch (e: Exception) {
            // Sem rede: o que o Index já conhece da pasta.
            ListingCache(ctx).read(root.id, id) ?: throw e
        }
        remember(root, id, out)
        return out
    }

    private fun remember(root: Root, parent: String, items: List<FileItem>) {
        for (it in items) seen.put("${root.id}|$parent|${it.id}", it)
    }

    /**
     * Algum id do caminho é uma pasta bloqueada ou está dentro de uma. No aparelho também compara
     * o caminho sem diferenciar maiúsculas, acentos compostos e caracteres invisíveis: o
     * armazenamento do Android trata esses nomes como o mesmo arquivo.
     */
    private fun blocked(root: Root, ids: List<String>): Boolean {
        if (Vault.isEmpty(ctx)) return false
        if (Vault.isHiddenRoot(ctx, root) || ids.any { Vault.isHidden(ctx, root.id, it) }) return true
        val path = Vault.localPathOf(root, ids.last())?.let { fold(it.trimEnd('/') + "/") } ?: return false
        return Vault.protectedPaths(ctx).any { path.startsWith(fold(it)) }
    }

    private fun fold(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKD)
        .filterNot { Character.getType(it) == Character.FORMAT.toInt() || it in '\uFE00'..'\uFE0F' || it == '\u034F' }
        .uppercase().lowercase()

    /** O seletor do sistema com o Index bloqueado: pede a autenticação. Quem já recebeu acesso continua lendo. */
    private fun requireUnlocked() {
        if (!AppLock.enabled(ctx) || SystemClock.elapsedRealtime() < unlockedUntil) return
        if (ctx.checkCallingPermission(android.Manifest.permission.MANAGE_DOCUMENTS) != PackageManager.PERMISSION_GRANTED) return
        val pi = PendingIntent.getActivity(
            ctx, 0,
            Intent(PickFileActivity.ACTION_UNLOCK).setComponent(ComponentName(ctx, PickFileActivity::class.java)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        throw AuthenticationRequiredException(SecurityException("Index bloqueado"), pi)
    }

    companion object {
        private const val TOP = "index"
        private const val LIST_TTL_MS = 20_000L
        private const val UNLOCK_MS = 5 * 60_000L
        private const val SAF_STORAGE = "com.android.externalstorage.documents"

        private val seen = LruCache<String, FileItem>(4000)
        private val listed = LruCache<String, Pair<Long, List<FileItem>>>(16)
        @Volatile private var unlockedUntil = 0L

        fun authority(ctx: Context) = ctx.packageName + ".documents"

        /** Autenticação feita: o seletor do Android pode listar as pastas do Index por 5 min. */
        fun unlock(ctx: Context) {
            unlockedUntil = SystemClock.elapsedRealtime() + UNLOCK_MS
            ctx.contentResolver.notifyChange(DocumentsContract.buildChildDocumentsUri(authority(ctx), TOP), null)
        }

        /** Ligado ou desligado nas Configurações. */
        fun rootsChanged(ctx: Context) =
            ctx.contentResolver.notifyChange(DocumentsContract.buildRootsUri(authority(ctx)), null)

        /** Uri do item no fim de [ids] (da raiz até ele), para entregar a outro app. */
        fun uriFor(ctx: Context, root: Root, ids: List<String>): Uri {
            var doc = root.id.toString()
            for (i in 1 until ids.size) doc = childDoc(root, doc, ids[i - 1], ids[i])
            return DocumentsContract.buildDocumentUri(authority(ctx), doc)
        }

        private fun pathLike(r: Root) = r.isFile || (!r.isDrive && r.uri.authority == SAF_STORAGE)

        /** Id do filho [name] num armazenamento em que o id é o caminho; null se o nome tentaria sair da pasta. */
        private fun pathChild(parent: String, name: String): String? {
            if (name.isEmpty() || name == "." || name == ".." || '/' in name || '\u0000' in name) return null
            return if (parent.endsWith("/") || parent.endsWith(":")) parent + name else "$parent/$name"
        }

        private fun childDoc(root: Root, parentDoc: String, parentId: String, id: String): String {
            if (pathLike(root)) {
                val name = id.substringAfterLast('/').let { if (parentId.endsWith(":")) id.removePrefix(parentId) else it }
                if (pathChild(parentId, name) == id) return parentDoc + "/+" + Uri.encode(name)
            }
            return parentDoc + "/=" + Uri.encode(id)
        }

        private val ROOT_COLS = arrayOf(
            DocumentsContract.Root.COLUMN_ROOT_ID, DocumentsContract.Root.COLUMN_DOCUMENT_ID, DocumentsContract.Root.COLUMN_TITLE,
            DocumentsContract.Root.COLUMN_SUMMARY, DocumentsContract.Root.COLUMN_ICON, DocumentsContract.Root.COLUMN_MIME_TYPES,
            DocumentsContract.Root.COLUMN_FLAGS,
        )
        private val DOC_COLS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS,
        )
    }
}
