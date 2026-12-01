package app.index.files.ui.editor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import java.io.File

/** Abrir a foto para edição e gravar o resultado (formato do original e os dados EXIF). */
object PhotoSave {

    class Format(val ext: String, val mime: String, val compress: Bitmap.CompressFormat)

    /** Formato em que dá para gravar [ext]; null = não sabemos gravar (HEIC, BMP...: vira JPEG). */
    fun formatFor(ext: String): Format? = when (ext.lowercase()) {
        "jpg", "jpeg", "jfif", "jpe" -> Format(ext, "image/jpeg", Bitmap.CompressFormat.JPEG)
        "png" -> Format(ext, "image/png", Bitmap.CompressFormat.PNG)
        "webp" -> Format(
            ext, "image/webp",
            if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP,
        )
        else -> null
    }

    val JPEG = Format("jpg", "image/jpeg", Bitmap.CompressFormat.JPEG)

    class Loaded(val bmp: Bitmap, val origW: Int, val origH: Int) {
        val reduced get() = bmp.width < origW || bmp.height < origH
    }

    /**
     * Decodifica [file] para edição: já na orientação de exibição (EXIF aplicado) e limitado a
     * [maxPixels] (fotos enormes abrem reduzidas; quem chama avisa ao salvar por cima).
     */
    fun load(file: File, maxPixels: Long): Loaded? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var sample = 1
        while (o.outWidth.toLong() / sample * (o.outHeight / sample) > maxPixels) sample *= 2
        val raw = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: return null
        // Amostragem em potência de 2 pode passar do limite por pouco: reduz o resto.
        var b = raw
        val px = b.width.toLong() * b.height
        if (px > maxPixels) {
            val k = Math.sqrt(maxPixels.toDouble() / px)
            b = Bitmap.createScaledBitmap(raw, (raw.width * k).toInt().coerceAtLeast(1), (raw.height * k).toInt().coerceAtLeast(1), true)
            if (b !== raw) raw.recycle()
        }
        val orientation = runCatching {
            ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
        }
        val swap = orientation in intArrayOf(
            ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_TRANSVERSE, ExifInterface.ORIENTATION_ROTATE_270,
        )
        val shown = if (m.isIdentity) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true).also { if (it !== b) b.recycle() }
        val mutable = if (shown.isMutable && shown.config == Bitmap.Config.ARGB_8888) shown
        else shown.copy(Bitmap.Config.ARGB_8888, true).also { if (it !== shown) shown.recycle() }
        return Loaded(mutable, if (swap) o.outHeight else o.outWidth, if (swap) o.outWidth else o.outHeight)
    }

    /** Grava [b] em [out] no formato [f] e copia os dados EXIF de [original] (data, câmera, GPS...). */
    fun write(b: Bitmap, f: Format, out: File, original: File?) {
        out.outputStream().use { if (!b.compress(f.compress, 95, it)) throw java.io.IOException("não foi possível codificar a imagem") }
        if (original != null && f.compress != Bitmap.CompressFormat.PNG) runCatching { copyExif(original, out, b.width, b.height) }
    }

    /** Tags que descrevem o arquivo antigo (tamanho, miniatura, rotação): não vão para o novo. */
    private val SKIP = listOf(
        "ORIENTATION", "IMAGE_WIDTH", "IMAGE_LENGTH", "PIXEL_X", "PIXEL_Y", "THUMBNAIL", "JPEG_INTERCHANGE",
        "STRIP", "COMPRESSION", "BITS_PER_SAMPLE", "SAMPLES_PER_PIXEL", "PHOTOMETRIC", "PLANAR", "Y_CB_CR",
        "ROWS_PER", "SUBFILE", "DEFAULT_CROP", "XMP", "RW2", "ORF", "DNG",
    )

    private val tags: List<String> by lazy {
        ExifInterface::class.java.fields
            .filter { it.name.startsWith("TAG_") && it.type == String::class.java && java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .filter { f -> SKIP.none { f.name.contains(it) } }
            .mapNotNull { runCatching { it.get(null) as String }.getOrNull() }
            .distinct()
    }

    private fun copyExif(from: File, to: File, w: Int, h: Int) {
        val src = ExifInterface(from.path)
        val dst = ExifInterface(to.path)
        for (t in tags) {
            val v = src.getAttribute(t) ?: continue
            runCatching { dst.setAttribute(t, v) }
        }
        dst.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
        dst.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, w.toString())
        dst.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, h.toString())
        dst.saveAttributes()
    }
}
