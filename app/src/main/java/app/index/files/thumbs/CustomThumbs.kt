package app.index.files.thumbs

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import app.index.files.data.FileItem
import app.index.files.data.FileSource
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Miniaturas escolhidas pelo usuário ("Usar este quadro como miniatura" no player de vídeo).
 * Ficam num arquivo permanente (filesDir/thumbs_custom, um JPEG de até 768 px por vídeo), fora
 * do cache de miniaturas: "Limpar miniaturas" e a troca de local do cache não apagam a escolha,
 * e as miniaturas de todos os tamanhos passam a ser feitas a partir dela.
 * A chave é a origem + o id do arquivo: renomear/mover o vídeo volta à miniatura automática.
 * Pastas protegidas não usam (o arquivo ficaria sem cifra).
 */
object CustomThumbs {
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    private fun dir(ctx: Context) = File(ctx.applicationContext.filesDir, "thumbs_custom")

    private fun file(ctx: Context, tag: String, item: FileItem) = File(dir(ctx), hash("$tag|${item.id}") + ".jpg")

    fun has(ctx: Context, src: FileSource, item: FileItem) = file(ctx, src.cacheTag, item).isFile

    /** Grava a escolha e descarta as miniaturas antigas do vídeo (geradas de novo a partir dela). */
    fun save(ctx: Context, src: FileSource, item: FileItem, frame: Bitmap) {
        val f = file(ctx, src.cacheTag, item)
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
        changed(ctx, src, item)
    }

    /** Volta à miniatura automática. */
    fun clear(ctx: Context, src: FileSource, item: FileItem) {
        file(ctx, src.cacheTag, item).delete()
        changed(ctx, src, item)
    }

    /** Lida no lugar do quadro automático (lado maior ≈ [maxSide]); null = não há escolha. */
    fun load(ctx: Context, tag: String, item: FileItem, maxSide: Int): Bitmap? {
        val f = file(ctx, tag, item)
        if (!f.isFile) return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= maxSide) sample *= 2
        o.inJustDecodeBounds = false
        o.inSampleSize = sample
        return BitmapFactory.decodeFile(f.path, o)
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
