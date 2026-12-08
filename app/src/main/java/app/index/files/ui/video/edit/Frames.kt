package app.index.files.ui.video.edit

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.transformer.ExperimentalFrameExtractor
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Quadros do vídeo já com os efeitos (girar, recortar, cores, tamanho), um de cada vez, para
 * "extrair quadro" e o GIF. Chamar de uma thread de trabalho (bloqueia até o quadro sair).
 */
@UnstableApi
class Frames(ctx: Context, uri: Uri, effects: List<Effect>) : AutoCloseable {
    private val ht = HandlerThread("frames").apply { start() }
    private val h = Handler(ht.looper)
    private var fx: ExperimentalFrameExtractor? = null

    init {
        val app = ctx.applicationContext
        onLooper {
            fx = ExperimentalFrameExtractor(
                app,
                ExperimentalFrameExtractor.Configuration.Builder().setSeekParameters(SeekParameters.EXACT).build(),
            ).apply { setMediaItem(MediaItem.fromUri(uri), effects) }
        }
    }

    private fun onLooper(block: () -> Unit) {
        val latch = CountDownLatch(1)
        var err: Throwable? = null
        h.post {
            try {
                block()
            } catch (e: Throwable) {
                err = e
            } finally {
                latch.countDown()
            }
        }
        latch.await()
        err?.let { throw it }
    }

    /** O quadro em [ms] (do arquivo). */
    fun get(ms: Long): Bitmap {
        var f: ListenableFuture<ExperimentalFrameExtractor.Frame>? = null
        onLooper { f = fx!!.getFrame(ms) }
        return f!!.get(30, TimeUnit.SECONDS).bitmap
    }

    override fun close() {
        runCatching { onLooper { fx?.release() } }
        ht.quitSafely()
    }
}
