package app.index.files.ui.video.cast

/** Legenda ao lado do vídeo, já no servidor: WebVTT (Chromecast) e SRT (TVs Samsung no DLNA). */
class CastSub(val label: String, val vttUrl: String, val srtUrl: String?)

/** O que vai para a TV: endereço do vídeo no [CastServer], tipo, título e legendas. */
class CastMedia(
    val url: String,
    val mime: String,
    /** Vazio em pasta bloqueada (o nome não vai para a TV). */
    val title: String,
    val subs: List<CastSub>,
    /** Legenda ligada em [subs] (-1 = nenhuma). */
    val sub: Int,
    val startMs: Long,
) {
    fun withSub(i: Int, startMs: Long) = CastMedia(url, mime, title, subs, i, startMs)
}

/** Aparelho achado na rede: Chromecast ou TV DLNA. */
abstract class CastDevice(val id: String, val name: String) {
    /** Liga e começa a tocar [media]; o estado chega por [CastRemote.Listener]. */
    abstract fun connect(media: CastMedia, listener: CastRemote.Listener): CastRemote
}

/** Trilha de áudio informada pela TV. */
class CastAudio(val id: Long, val label: String)

/** Projeção em andamento, com os controles da TV. Chamadas na thread principal. */
interface CastRemote {
    val deviceName: String
    /** TV DLNA (legenda só nas Samsung, sem trilhas de áudio). */
    val isDlna: Boolean

    interface Listener {
        /** Posição, duração (0 = ainda não sabe), tocando; na thread principal. */
        fun onState(positionMs: Long, durationMs: Long, playing: Boolean, ended: Boolean)
        /** Conexão caiu ou a TV recusou o vídeo. */
        fun onFailed(message: Int)
    }

    val positionMs: Long
    val durationMs: Long
    val playing: Boolean

    fun play()
    fun pause()
    fun seek(ms: Long)
    /** Outro vídeo na mesma TV (lista de reprodução, deslizar para o lado). */
    fun load(media: CastMedia)
    /** Para na TV e desconecta. */
    fun stop()

    /** Legenda: o Chromecast troca na hora; no DLNA só as Samsung, recarregando no mesmo ponto. */
    val subsSupported: Boolean
    fun setSub(i: Int)

    /** Trilhas de áudio que a TV informou (vazio: ela não informa para este vídeo). */
    fun audioTracks(): List<CastAudio>
    val activeAudio: Long?
    fun setAudio(id: Long)

    /** Volume da TV, um passo para cima (+1) ou para baixo (-1); false = a TV não aceita. */
    fun volume(step: Int): Boolean
}
