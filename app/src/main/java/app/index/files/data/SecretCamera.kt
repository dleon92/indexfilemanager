package app.index.files.data

import android.content.Context
import app.index.files.security.Vault
import app.index.files.security.VaultEntry
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Câmera secreta: a câmera do sistema grava num arquivo privado do Index ([pendingDir], fora da
 * galeria) e daqui vai sempre para a pasta interna "Câmera secreta" ([ensureInternal]), que já
 * nasce bloqueada e não pode ser desbloqueada. Se não der para guardar, o arquivo espera e vai na
 * próxima vez ([flush]).
 */
object SecretCamera {

    /** Pasta que recebe: sempre a interna da câmera secreta. Bloqueante na primeira vez (cria a pasta). */
    fun targetEntry(ctx: Context): VaultEntry? = ensureInternal(ctx)

    @Volatile private var internalId: String? = null

    /**
     * Pasta interna do Index (armazenamento privado do app, fora da galeria e invisível para
     * outros apps), já bloqueada e fixa: não pode ser desbloqueada. Criada na primeira vez.
     * Some se o app for desinstalado ou os dados forem apagados.
     */
    @Synchronized
    fun ensureInternal(ctx: Context): VaultEntry? {
        internalId?.let { id -> Vault.entry(ctx, id)?.let { return it } }
        Vault.entries(ctx).firstOrNull { it.fixed }?.let { internalId = it.id; return it }
        return runCatching {
            val dir = File(ctx.filesDir, INTERNAL_DIR).apply { mkdirs() }
            val name = ctx.getString(app.index.files.R.string.secret_cam_internal)
            val rootId = Roots.addFile(ctx, dir, name).takeIf { it > 0 }
                ?: Roots.allIncludingProtected(ctx).firstOrNull { it.isFile && it.docId == dir.absolutePath }?.id
                ?: return null
            val r = Roots.get(ctx, rootId) ?: return null
            Protection.protect(ctx, r, listOf(r.docId), listOf(r.alias), Vault.METHOD_APP, null, fixed = true)
                .also { internalId = it.id }
        }.getOrNull()
    }

    private const val INTERNAL_DIR = "secret_camera"

    fun pendingDir(ctx: Context) = File(ctx.filesDir, "secretcam").apply { mkdirs() }

    /**
     * Arquivo novo para a câmera gravar ([video] = .mp4, senão .jpg), com ".part" no fim enquanto
     * é gravado: o [flush] não pega arquivo pela metade. Depois de gravado, [finish].
     */
    @Synchronized
    fun newFile(ctx: Context, video: Boolean): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val pre = if (video) "VID_" else "IMG_"
        val ext = if (video) ".mp4" else ".jpg"
        var name = pre + stamp + ext
        var n = 1
        while (File(pendingDir(ctx), name).exists() || File(pendingDir(ctx), name + PART).exists()) name = pre + stamp + "_" + n++ + ext
        return File(pendingDir(ctx), name + PART).also { it.createNewFile() }
    }

    /** Arquivo gravado por inteiro: tira o ".part" para o [flush] levar. */
    fun finish(f: File): Boolean = f.renameTo(File(f.parentFile, f.name.removeSuffix(PART)))

    private const val PART = ".part"

    /**
     * Leva tudo o que está guardado para a pasta bloqueada. Bloqueante e um de cada vez (fotos
     * em sequência chamam várias vezes). Devolve quantos foram; -1 = a pasta não está disponível.
     * Arquivos vazios são apagados; ".part" esquecido há mais de um dia também.
     */
    @Synchronized
    fun flush(ctx: Context): Int {
        val all = pendingDir(ctx).listFiles()?.filter { it.isFile }.orEmpty()
        val old = System.currentTimeMillis() - 24 * 3600_000L
        for (f in all) if (f.name.endsWith(PART) && f.lastModified() < old) f.delete()
        val files = all.filter { !it.name.endsWith(PART) }
        for (f in files) if (f.length() == 0L) f.delete()
        val left = files.filter { it.exists() }
        if (left.isEmpty()) return 0
        val e = targetEntry(ctx) ?: return -1
        val root = Roots.get(ctx, e.rootId) ?: return -1
        val src = Roots.source(ctx, root)
        var done = 0
        for (f in left.sortedBy { it.name }) {
            val mime = if (f.name.endsWith(".mp4")) "video/mp4" else "image/jpeg"
            f.inputStream().use { src.write(e.folderId, f.name, mime, f.length(), it, { false }, {}) }
            f.delete()
            done++
        }
        return done
    }

    fun pendingCount(ctx: Context) = pendingDir(ctx).listFiles()?.count { it.isFile && it.length() > 0 && !it.name.endsWith(PART) } ?: 0
}
