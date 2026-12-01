package app.index.files.ui.audio

import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import app.index.files.Bg
import app.index.files.R
import app.index.files.audio.AudioPlayer
import app.index.files.audio.AudioService

/**
 * Barra do player (música atual, tocar/pausar, próxima, parar) no pé da tela do app e da
 * página de músicas. [dark]: cores fixas da página de músicas (senão, as do tema).
 */
class MiniBar(private val bar: View, private val dark: Boolean, private val onOpen: () -> Unit) {
    private var listening: MediaController? = null
    private var artKey: Any? = null
    /** false = a tela que hospeda a barra pediu para escondê-la (player aberto por cima). */
    var allowed = true

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refresh()
    }

    init {
        bar.setOnClickListener { onOpen() }
        bar.findViewById<View>(R.id.mini_play).setOnClickListener {
            val c = AudioPlayer.controller ?: return@setOnClickListener
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            if (c.playWhenReady) c.pause() else c.play()
        }
        bar.findViewById<View>(R.id.mini_next).setOnClickListener { AudioPlayer.controller?.seekToNext() }
        bar.findViewById<View>(R.id.mini_close).setOnClickListener {
            AudioPlayer.stop(bar.context)
            detach()
            refresh()
        }
        if (dark) {
            bar.setBackgroundColor(0xFF242424.toInt())
            bar.findViewById<TextView>(R.id.mini_title).setTextColor(0xFFFFFFFF.toInt())
            bar.findViewById<TextView>(R.id.mini_artist).setTextColor(0xFFB3B3B3.toInt())
            for (id in intArrayOf(R.id.mini_play, R.id.mini_next)) bar.findViewById<ImageButton>(id).setColorFilter(0xFFFFFFFF.toInt())
            bar.findViewById<ImageButton>(R.id.mini_close).setColorFilter(0xFFB3B3B3.toInt())
        }
    }

    /** Liga ao serviço se ele estiver vivo (o app voltou à tela). */
    fun attach() {
        if (!AudioService.running) return refresh()
        AudioPlayer.connect(bar.context) { refresh() }
    }

    fun detach() {
        listening?.removeListener(listener)
        listening = null
    }

    fun refresh() {
        val c = AudioPlayer.controller
        if (c != null && listening !== c && AudioService.running) {
            listening?.removeListener(listener)
            listening = c
            c.addListener(listener)
        }
        val show = allowed && AudioPlayer.hasQueue
        bar.visibility = if (show) View.VISIBLE else View.GONE
        if (!show || c == null) return
        val md = c.mediaMetadata
        val item = c.currentMediaItem
        bar.findViewById<TextView>(R.id.mini_title).text =
            md.title ?: md.displayTitle ?: item?.let { AudioPlayer.trackOf(it)?.title } ?: ""
        bar.findViewById<TextView>(R.id.mini_artist).text = md.artist ?: md.albumArtist ?: bar.context.getString(R.string.audio_unknown_artist)
        bar.findViewById<ImageButton>(R.id.mini_play).setImageResource(
            if (c.playWhenReady && c.playbackState != Player.STATE_ENDED) R.drawable.ic_pause else R.drawable.ic_play,
        )
        val data = md.artworkData
        val uri = md.artworkUri?.toString() ?: item?.let { AudioPlayer.folderCover(it) }
        val key: Any? = data ?: uri
        if (key == artKey) return
        artKey = key
        val img = bar.findViewById<ImageView>(R.id.mini_cover)
        img.clipToOutline = true
        if (key == null) return note(img)
        val ctx = bar.context.applicationContext
        Bg.quiet({
            if (data != null) AudioFragment.decode(data, 160) else ArtLoader.decode(ctx, uri!!, 160)
        }) { res ->
            if (artKey !== key) return@quiet
            val b = res.getOrNull() ?: return@quiet note(img)
            img.clearColorFilter()
            img.scaleType = ImageView.ScaleType.CENTER_CROP
            img.setImageBitmap(b)
        }
    }

    private fun note(img: ImageView) {
        img.setColorFilter(0xFF8A8A8A.toInt())
        img.scaleType = ImageView.ScaleType.CENTER
        img.setImageResource(R.drawable.ic_music_note)
    }
}
