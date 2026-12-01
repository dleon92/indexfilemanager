package app.index.files.ui.audio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import app.index.files.data.music.MusicScanner
import java.io.File
import java.util.Collections
import java.util.concurrent.Executors

/**
 * Imagens do Index Music (capas, fotos de artistas): reduzidas ao tamanho pedido, em cache na
 * memória e no disco (filesDir/art_thumbs), para abrir na hora, sem rede e sem reler o
 * arquivo de música. [resolve] roda fora da main thread e pode ir à rede (fonte pública).
 */
object ArtLoader {
    /** Teto do cache de miniaturas no disco. */
    private const val DISK_MAX = 80L * 1024 * 1024

    private val exec = Executors.newFixedThreadPool(3) { r -> Thread(r, "index-art").apply { priority = Thread.NORM_PRIORITY - 1 } }
    private val main = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 10).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val missing = Collections.synchronizedSet(HashSet<String>())
    @Volatile private var trimmed = false

    /**
     * Mostra a imagem de [key] (ou [placeholder] enquanto carrega / se não houver). [tint]
     * pinta só o ícone provisório; a imagem aparece com as cores dela.
     */
    fun bind(iv: ImageView, key: String, sizePx: Int, placeholder: Int, tint: Int? = null, resolve: (Context) -> String?) {
        val bucket = bucket(sizePx)
        val mem = "$key@$bucket"
        iv.setTag(TAG_ID, mem)
        cache.get(mem)?.let { return show(iv, it) }
        iv.scaleType = ImageView.ScaleType.CENTER
        iv.setImageResource(placeholder)
        if (tint != null) iv.setColorFilter(tint) else iv.clearColorFilter()
        if (mem in missing) return
        val app = iv.context.applicationContext
        exec.execute {
            val b = runCatching { load(app, key, bucket, resolve) }.getOrNull()
            if (b == null) missing.add(mem) else cache.put(mem, b)
            main.post { if (b != null && iv.getTag(TAG_ID) == mem) show(iv, b) }
        }
    }

    private fun show(iv: ImageView, b: Bitmap) {
        iv.clearColorFilter()
        iv.scaleType = ImageView.ScaleType.CENTER_CROP
        iv.setImageBitmap(b)
    }

    /** Tamanhos fixos: a mesma miniatura serve a várias telas. */
    private fun bucket(px: Int) = when {
        px <= 160 -> 160
        px <= 320 -> 320
        else -> 640
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "art_thumbs")

    private fun load(ctx: Context, key: String, size: Int, resolve: (Context) -> String?): Bitmap? {
        val f = File(dir(ctx), MusicScanner.md5(key) + "_" + size + ".jpg")
        if (f.length() > 0) {
            BitmapFactory.decodeFile(f.path)?.let {
                f.setLastModified(System.currentTimeMillis())
                return it
            }
        }
        val b = resolve(ctx)?.let { decode(ctx, it, size) } ?: return null
        val out = scaled(b, size)
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".part")
            tmp.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 86, it) }
            tmp.renameTo(f)
        }
        if (!trimmed) {
            trimmed = true
            trim(ctx)
        }
        return out
    }

    /** Lado menor = [size] (a imagem decodificada pode vir até 2x maior). */
    private fun scaled(b: Bitmap, size: Int): Bitmap {
        val side = minOf(b.width, b.height)
        if (side <= size * 1.2f) return b
        val k = size.toFloat() / side
        return Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true)
    }

    /** Uma vez por abertura do app: apaga as miniaturas menos usadas acima do teto. */
    private fun trim(ctx: Context) {
        val files = dir(ctx).listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        if (total <= DISK_MAX) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= DISK_MAX * 3 / 4) break
            total -= f.length()
            f.delete()
        }
    }

    /** Esquece as falhas (depois de varrer de novo ou ligar as fontes públicas). */
    fun retryMissing() = missing.clear()

    /** Apaga as miniaturas guardadas (Configurações, junto com as imagens de fontes públicas). */
    fun clearDisk(ctx: Context) {
        cache.evictAll()
        missing.clear()
        dir(ctx).deleteRecursively()
    }

    fun decode(ctx: Context, path: String, size: Int): Bitmap? {
        fun open() = if (path.startsWith("content://") || path.startsWith("file://")) {
            ctx.contentResolver.openInputStream(Uri.parse(path))
        } else {
            File(path).takeIf { it.isFile }?.inputStream()
        }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // Só as dimensões: decodeStream devolve null de propósito (não é falha).
        val first = open() ?: return null
        first.use { BitmapFactory.decodeStream(it, null, o) }
        if (o.outWidth <= 0) return null
        var s = 1
        while (minOf(o.outWidth, o.outHeight) / (s * 2) >= size) s *= 2
        return open()?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) }
    }

    private val TAG_ID = app.index.files.R.id.audio_art_key
}
