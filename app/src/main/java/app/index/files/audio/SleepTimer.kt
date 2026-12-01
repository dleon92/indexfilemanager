package app.index.files.audio

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/**
 * Timer para dormir do player: pausa depois de X minutos (o volume desce nos últimos
 * [FADE_MS]) ou no fim da música atual. Vive no processo junto com o [AudioService]; acaba
 * sozinho se o player for parado. Tudo na main thread.
 */
object SleepTimer {
    private const val FADE_MS = 20_000L
    private const val TICK_MS = 500L

    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<() -> Unit>()
    private var player: ExoPlayer? = null

    /** Hora (elapsedRealtime) de pausar; 0 = desligado. */
    var endsAt = 0L
        private set

    /** Pausar no fim da música atual. */
    var endOfTrack = false
        private set

    val active get() = endsAt > 0 || endOfTrack

    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)
    private fun changed() = listeners.toList().forEach { it() }

    /** Restante em ms (0 se desligado ou no modo "fim da música"). */
    fun remaining(): Long = if (endsAt > 0) (endsAt - SystemClock.elapsedRealtime()).coerceAtLeast(0) else 0

    internal fun attach(p: ExoPlayer) {
        player = p
        p.addListener(trackListener)
    }

    internal fun detach(p: ExoPlayer) {
        p.removeListener(trackListener)
        if (player === p) player = null
        cancel()
    }

    fun start(minutes: Int) {
        cancel()
        endsAt = SystemClock.elapsedRealtime() + minutes * 60_000L
        main.postDelayed(tick, TICK_MS)
        changed()
    }

    fun startEndOfTrack() {
        cancel()
        endOfTrack = true
        player?.pauseAtEndOfMediaItems = true
        changed()
    }

    fun cancel() {
        main.removeCallbacks(tick)
        val wasActive = active
        endsAt = 0
        if (endOfTrack) player?.pauseAtEndOfMediaItems = false
        endOfTrack = false
        player?.volume = 1f
        if (wasActive) changed()
    }

    private val tick = object : Runnable {
        override fun run() {
            val p = player
            val left = remaining()
            if (p == null) return cancel()
            if (left <= 0) {
                p.pause()
                cancel()
                return
            }
            // Desce o volume aos poucos no fim (só enquanto toca).
            p.volume = if (left < FADE_MS) (left.toFloat() / FADE_MS).coerceIn(0.05f, 1f) else 1f
            changed()
            main.postDelayed(this, TICK_MS)
        }
    }

    private val trackListener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Pausou no fim da música (o pedido foi atendido): o timer acaba.
            if (endOfTrack && !playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) cancel()
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_IDLE && player?.mediaItemCount == 0) cancel()
            // Última música sem repetir: acabou a fila, o timer não tem mais o que fazer.
            if (state == Player.STATE_ENDED && endOfTrack) cancel()
        }
    }
}
