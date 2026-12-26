package app.index.files.thumbs

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import app.index.files.data.FileItem
import app.index.files.data.FileSource
import app.index.files.data.VaultSource
import app.index.files.security.Crypto
import app.index.files.security.Vault
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Miniaturas escolhidas pelo usuário ("Usar este quadro como miniatura" no player de vídeo).
 * Ficam num arquivo permanente (filesDir/thumbs_custom, um JPEG de até 768 px por vídeo), fora
 * do cache de miniaturas: "Limpar miniaturas" e a troca de local do cache não apagam a escolha,
 * e as miniaturas de todos os tamanhos passam a ser feitas a partir dela.
 * A chave é a origem + o id do arquivo: renomear/mover o vídeo volta à miniatura automática.
 * Pastas bloqueadas: a escolha fica cifrada (chave de dados do cofre) em `files/vault/<id>/c/`,
 * apagada junto com a proteção, nunca no diretório comum.
 */
object CustomThumbs {
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    private fun dir(ctx: Context) = File(ctx.applicationContext.filesDir, "thumbs_custom")

    private fun file(ctx: Context, src: FileSource, item: FileItem): File {
        val h = hash("${src.cacheTag}|${item.id}")
        return if (src is VaultSource) File(File(File(Vault.dir(ctx), src.entry.id), "c"), h)
        else File(dir(ctx), "$h.jpg")
    }

    fun has(ctx: Context, src: FileSource, item: FileItem) = file(ctx, src, item).isFile

    /** Grava a escolha e descarta as miniaturas antigas do vídeo (geradas de novo a partir dela). */
    fun save(ctx: Context, src: FileSource, item: FileItem, frame: Bitmap) {
        val f = file(ctx, src, item)
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        if (src is VaultSource) {
            val bos = ByteArrayOutputStream()
            frame.compress(Bitmap.CompressFormat.JPEG, 90, bos)
            tmp.writeBytes(Crypto.encrypt(Vault.dataKey(ctx.applicationContext), bos.toByteArray()))
        } else {
            tmp.outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
        changed(ctx, src, item)
    }

    /** Volta à miniatura automática. */
    fun clear(ctx: Context, src: FileSource, item: FileItem) {
        file(ctx, src, item).delete()
        changed(ctx, src, item)
    }

    /** Lida no lugar do quadro automático (lado maior ≈ [maxSide]); null = não há escolha. */
    fun load(ctx: Context, src: FileSource, item: FileItem, maxSide: Int): Bitmap? {
        val f = file(ctx, src, item)
        if (!f.isFile) return null
        val bytes = if (src is VaultSource) Crypto.decrypt(Vault.dataKey(ctx.applicationContext), f.readBytes()) else null
        fun decode(o: BitmapFactory.Options): Bitmap? =
            if (bytes != null) BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o) else BitmapFactory.decodeFile(f.path, o)
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        decode(o)
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= maxSide) sample *= 2
        o.inJustDecodeBounds = false
        o.inSampleSize = sample
        return decode(o)
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    private fun changed(ctx: Context, src: FileSource, item: FileItem) {
        ThumbnailManager.get(ctx).forget(src, listOf(item))
        main.post { listeners.forEach { runCatching { it() } } }
    }

    /** FNV-1a 64 bits (mesmo esquema do cache de miniaturas). */
    private fun hash(s: String): String {
        var h = -0x340d631b7bdddcdbL
        for (c in s) {
            h = h xor c.code.toLong()
            h *= 0x100000001b3L
        }
        return java.lang.Long.toHexString(h)
    }
}
