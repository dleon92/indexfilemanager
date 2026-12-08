package app.index.files.ui.video.edit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.view.View
import app.index.files.Bg
import app.index.files.ui.audio.edit.WaveformView

/**
 * Miniaturas da linha do tempo, geradas sob demanda em baixa resolução (só as que aparecem; um
 * leitor em segundo plano, o pedido mais recente primeiro) e guardadas num cache pequeno.
 */
class ThumbStrip(
    ctx: Context, private val uri: Uri, private val aspect: Float, private val view: View,
    /** Imagem parada: a mesma miniatura em toda a linha. */
    private val still: Boolean = false,
) : WaveformView.Painter {

    private val app = ctx.applicationContext
    private val cache = object : LruCache<Long, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap) = value.byteCount
    }
    private val lock = Object()
    /** Pedidos pendentes (o último pedido vem primeiro). */
    private val wanted = LinkedHashSet<Long>()
    @Volatile private var closed = false
    private var thread: Thread? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val empty = Paint().apply { color = 0xFF222222.toInt() }
    private val src = Rect()
    private val dst = RectF()
    private var thumbH = 0

    override fun draw(c: Canvas, left: Float, top: Float, right: Float, bottom: Float, viewStartMs: Double, viewSpanMs: Double) {
        val h = bottom - top
        if (h <= 0) return
        thumbH = h.toInt()
        val tileW = (h * aspect).coerceIn(h * 0.4f, h * 2.5f)
        // Grade de tempo fixa por nível de zoom: miniaturas reaproveitadas ao rolar.
        val stepMs = quantize(viewSpanMs * tileW / (right - left))
        val tw = (stepMs / viewSpanMs * (right - left)).toFloat()
        val n = ((right - left) / tw).toInt() + 1
        val missing = ArrayList<Long>()
        c.save()
        c.clipRect(left, top, right, bottom)
        val first = (viewStartMs / stepMs).toLong()
        for (i in 0..n) {
            val t = (first + i) * stepMs
            val x = left + ((t - viewStartMs) / viewSpanMs * (right - left)).toFloat()
            if (x > right) break
            dst.set(x, top, x + tw, bottom)
            val b = cache.get(key(t)) ?: nearest(t).also { missing.add(t) }
            if (b != null && !b.isRecycled) {
                // Corta para preencher o quadrinho sem distorcer.
                val ba = b.width.toFloat() / b.height
                val da = dst.width() / dst.height()
                if (ba > da) {
                    val w = (b.height * da).toInt()
                    src.set((b.width - w) / 2, 0, (b.width + w) / 2, b.height)
                } else {
                    val hh = (b.width / da).toInt()
                    src.set(0, (b.height - hh) / 2, b.width, (b.height + hh) / 2)
                }
                c.drawBitmap(b, src, dst, paint)
            } else {
                c.drawRect(dst, empty)
            }
        }
        c.restore()
        if (missing.isNotEmpty()) request(missing)
    }

    /** Passo em ms arredondado para uma potência de 2 de 100 ms. */
    private fun quantize(ms: Double): Long {
        var s = 100L
        while (s < ms) s *= 2
        return s
    }

    private fun key(t: Long) = t

    /** Enquanto a certa não chega, a mais próxima já pronta (evita buracos ao dar zoom). */
    private fun nearest(t: Long): Bitmap? {
        var best: Bitmap? = null
        var bd = Long.MAX_VALUE
        for ((k, v) in cache.snapshot()) {
            val d = kotlin.math.abs(k - t)
            if (d < bd) {
                bd = d
                best = v
            }
        }
        return best
    }

    private fun request(ts: List<Long>) {
        synchronized(lock) {
            wanted.clear()
            ts.forEach { wanted.add(it) }
            lock.notifyAll()
            if (thread == null) {
                thread = Thread({ loop() }, "video-thumbs").apply {
                    priority = Thread.MIN_PRIORITY
                    start()
                }
            }
        }
    }

    private fun loop() {
        if (still) {
            stillLoop()
            return
        }
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(app, uri)
            while (!closed) {
                val t = synchronized(lock) {
                    while (wanted.isEmpty() && !closed) lock.wait()
                    if (closed) return
                    wanted.first().also { wanted.remove(it) }
                }
                if (cache.get(key(t)) != null) continue
                val h = thumbH.coerceIn(48, 160)
                val w = (h * aspect).toInt().coerceIn(32, 400)
                val b = runCatching {
                    if (Build.VERSION.SDK_INT >= 27) {
                        mmr.getScaledFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h)
                    } else {
                        mmr.getFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { full ->
                            Bitmap.createScaledBitmap(full, w, h, true).also { if (it !== full) full.recycle() }
                        }
                    }
                }.getOrNull() ?: continue
                if (closed) {
                    b.recycle()
                    return
                }
                cache.put(key(t), b)
                Bg.main.post { view.invalidate() }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun stillLoop() {
        val b = runCatching { app.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = 8 }) } }.getOrNull()
        while (!closed) {
            val t = synchronized(lock) {
                while (wanted.isEmpty() && !closed) lock.wait()
                if (closed) return
                wanted.first().also { wanted.remove(it) }
            }
            if (b == null) continue
            cache.put(key(t), b)
            Bg.main.post { view.invalidate() }
        }
    }

    fun close() {
        closed = true
        synchronized(lock) { lock.notifyAll() }
        cache.evictAll()
    }
}
