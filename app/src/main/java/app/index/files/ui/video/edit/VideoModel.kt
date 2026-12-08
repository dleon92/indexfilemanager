package app.index.files.ui.video.edit

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import app.index.files.data.FileItem
import app.index.files.data.FileSource

/**
 * Um vídeo de entrada: lido direto pelo [uri] (arquivo, documento do SAF ou cópia em cache do
 * Drive). [item]/[source]: de onde veio, para salvar por cima ou na mesma pasta (null = veio de
 * outro app pelo [uri]).
 */
class VideoSrc(
    val uri: Uri,
    val name: String,
    val size: Long,
    val item: FileItem?,
    val source: FileSource?,
    val parentId: String?,
    /** Cópia temporária (Drive, outro app sem acesso aleatório): apagar ao fechar. */
    val temp: java.io.File? = null,
    /** Veio de outro app com ACTION_EDIT (pode gravar por cima pelo [uri]). */
    val externalWritable: Boolean = false,
)

/** O que o editor precisa saber de um vídeo (lido uma vez ao abrir). */
class VideoInfo(
    val durationMs: Long,
    /** Tamanho já girado pela rotação do arquivo (como aparece na tela). */
    val width: Int,
    val height: Int,
    val rotation: Int,
    val fps: Float,
    val videoMime: String,
    val audioMime: String?,
    val bitrate: Int,
    val hdr: Boolean,
    val location: String?,
    /** Imagem parada usada como clipe ([durationMs] = quanto tempo aparece). */
    val image: Boolean = false,
) {
    val hasAudio get() = audioMime != null

    companion object {
        /** null = não é um vídeo que o aparelho consiga ler. */
        fun read(ctx: Context, uri: Uri): VideoInfo? {
            val ex = MediaExtractor()
            try {
                ex.setDataSource(ctx, uri, null)
                var v: MediaFormat? = null
                var a: MediaFormat? = null
                for (i in 0 until ex.trackCount) {
                    val f = ex.getTrackFormat(i)
                    val m = f.getString(MediaFormat.KEY_MIME) ?: continue
                    if (m.startsWith("video/") && v == null) v = f
                    if (m.startsWith("audio/") && a == null) a = f
                }
                v ?: return null
                val mmr = MediaMetadataRetriever()
                var dur = 0L
                var rot = 0
                var br = 0
                var loc: String? = null
                try {
                    mmr.setDataSource(ctx, uri)
                    dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                    rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    br = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
                    loc = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)
                } catch (_: Exception) {
                } finally {
                    runCatching { mmr.release() }
                }
                if (dur <= 0 && v.containsKey(MediaFormat.KEY_DURATION)) dur = v.getLong(MediaFormat.KEY_DURATION) / 1000
                if (dur <= 0) return null
                if (rot == 0 && v.containsKey("rotation-degrees")) rot = v.getInteger("rotation-degrees")
                rot = ((rot % 360) + 360) % 360
                var w = v.getInteger(MediaFormat.KEY_WIDTH)
                var h = v.getInteger(MediaFormat.KEY_HEIGHT)
                if (rot == 90 || rot == 270) w = h.also { h = w }
                val fps = if (v.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                    runCatching { v.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }.getOrElse { runCatching { v.getFloat(MediaFormat.KEY_FRAME_RATE) }.getOrDefault(30f) }
                } else 30f
                val transfer = if (Build.VERSION.SDK_INT >= 24 && v.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) v.getInteger(MediaFormat.KEY_COLOR_TRANSFER) else 0
                val hdr = transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG
                return VideoInfo(
                    dur, w, h, rot, fps.takeIf { it in 1f..240f } ?: 30f,
                    v.getString(MediaFormat.KEY_MIME) ?: "", a?.getString(MediaFormat.KEY_MIME), br, hdr, loc,
                )
            } catch (_: Exception) {
                return null
            } finally {
                ex.release()
            }
        }
    }
}

/** Efeitos de um trecho (cada trecho pode ter os seus). */
data class SegFx(
    val color: ColorFx = ColorFx(),
    /** Giro só deste trecho (0, 90, 180, 270, horário), encaixado no quadro do vídeo. */
    val rotation: Int = 0,
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    /** ×100: 10 (0,1×) a 1000 (10×). */
    val speed100: Int = 100,
    val mute: Boolean = false,
    /** % do áudio original (0 a 200). */
    val volume: Int = 100,
) {
    val speed get() = speed100 / 100f
    val isPlain get() = this == SegFx()
    /** Imagem sem mudança (sem cores nem espelho). */
    val visualPlain get() = color.isPlain && !flipH && !flipV && rotation == 0
}

/**
 * Um trecho do arquivo, de [from] a [to] (ms). Os trechos de um clipe cobrem o arquivo todo, em
 * ordem; [removed] = apagado (fica fora do resultado). [id] liga textos e formas ao trecho.
 */
class Seg(val id: Int, var from: Long, var to: Long, var fx: SegFx = SegFx(), var removed: Boolean = false) {
    fun copy() = Seg(id, from, to, fx, removed)
    fun same(o: Seg) = id == o.id && from == o.from && to == o.to && fx == o.fx && removed == o.removed
    val len get() = to - from

    companion object {
        private var next = 1
        fun newId() = next++
    }
}

/** Uma parte que fica no resultado: [r] (ms do arquivo) com os efeitos de [seg]. */
class Part(val r: LongRange, val seg: Seg) {
    val len get() = r.last - r.first + 1
    val outMs get() = (len / seg.fx.speed).toLong()
}

/** Um clipe na lista de juntar: o vídeo, o que fica dele (início e fim) e os trechos. */
class Clip(val src: VideoSrc, val info: VideoInfo) {
    var startMs = 0L
    var endMs = info.durationMs
    val segs = arrayListOf(Seg(Seg.newId(), 0, info.durationMs))

    /** Partes que ficam, em ordem (trechos não apagados, dentro do início e do fim). */
    fun keep(): List<Part> = segs.mapNotNull { s ->
        if (s.removed) return@mapNotNull null
        val a = maxOf(s.from, startMs)
        val b = minOf(s.to, endMs)
        if (b - a < 1) null else Part(a until b, s)
    }

    /** Trechos mantidos juntando os vizinhos (para o corte rápido). */
    fun keepRanges(): List<LongRange> {
        val out = ArrayList<LongRange>()
        for (p in keep()) {
            val last = out.lastOrNull()
            if (last != null && last.last + 1 == p.r.first) out[out.size - 1] = last.first..p.r.last else out.add(p.r)
        }
        return out
    }

    fun keptMs() = keep().sumOf { it.len }
    fun outMs() = keep().sumOf { it.outMs }

    fun segAt(ms: Long): Seg = segs.firstOrNull { ms >= it.from && ms < it.to } ?: segs.last()

    /** Divide o trecho que contém [at]; devolve (o de antes, o novo) ou null se ficaria curto. */
    fun split(at: Long): Pair<Seg, Seg>? {
        val s = segs.firstOrNull { at > it.from && at < it.to } ?: return null
        if (at - s.from < MIN_SEG || s.to - at < MIN_SEG) return null
        val n = Seg(Seg.newId(), at, s.to, s.fx, s.removed)
        s.to = at
        segs.add(segs.indexOf(s) + 1, n)
        return s to n
    }

    val trimmed get() = startMs > 0 || endMs < info.durationMs || segs.any { it.removed }
    val edited get() = trimmed || segs.size > 1 || segs.any { !it.fx.isPlain }

    fun resetSegs() {
        segs.clear()
        segs.add(Seg(Seg.newId(), 0, info.durationMs))
        startMs = 0
        endMs = info.durationMs
    }

    companion object {
        /** Trecho mínimo (ms). */
        const val MIN_SEG = 100L
    }
}

/**
 * Texto ou forma por cima do vídeo (posições de 0 a 1 no quadro final). [segs]: ids dos trechos
 * onde aparece (null = o vídeo todo).
 */
class Overlay(
    val kind: Int,
    var text: String = "",
    var color: Int = 0xFFFFFFFF.toInt(),
    /** Tamanho em fração da altura do quadro (texto) ou da diagonal (formas). */
    var size: Float = 0.08f,
    var x: Float = 0.5f,
    var y: Float = 0.5f,
    /** Formas: largura e altura relativas; texto: fundo escuro atrás. */
    var w: Float = 0.3f,
    var h: Float = 0.2f,
    var filled: Boolean = false,
    var segs: Set<Int>? = null,
    /** Imagem sobreposta: caminho da cópia PNG (com transparência) no cache do editor. */
    var image: String? = null,
    /** Quando aparece no resultado (ms do vídeo final) e por quanto tempo (0 = até o fim). */
    var startMs: Long = 0,
    var durMs: Long = 0,
    /** Giro em graus (horário), em volta do centro. */
    var rot: Float = 0f,
    /** Texto: esticado na horizontal (1 = normal). */
    var sx: Float = 1f,
    /** Seta curva: curvatura (−1 a 1); lupa: aumento (vezes); desfoque e pixelado: força (0 a 1). */
    var amount: Float = 0f,
    /** Lupa, desfoque e pixelado: posição em cada quadro marcado (ms do vídeo final, em ordem). */
    val keys: ArrayList<Key> = ArrayList(),
) {
    /** Posição, tamanho e giro num momento do vídeo final. */
    data class Key(val t: Long, val x: Float, val y: Float, val w: Float, val h: Float, val rot: Float)

    fun copy() = Overlay(kind, text, color, size, x, y, w, h, filled, segs, image, startMs, durMs, rot, sx, amount, ArrayList(keys))

    fun same(o: Overlay) = kind == o.kind && text == o.text && color == o.color && size == o.size &&
        x == o.x && y == o.y && w == o.w && h == o.h && filled == o.filled && segs == o.segs && image == o.image &&
        startMs == o.startMs && durMs == o.durMs && rot == o.rot && sx == o.sx && amount == o.amount && keys == o.keys

    /** Onde está em [t]: entre dois quadros marcados vai de um ao outro; fora deles fica parado. */
    fun geoAt(t: Long): Key {
        if (keys.isEmpty()) return Key(t, x, y, w, h, rot)
        val i = keys.indexOfFirst { it.t >= t }
        if (i == 0) return keys[0]
        if (i < 0) return keys.last()
        val a = keys[i - 1]
        val b = keys[i]
        val k = ((t - a.t).toFloat() / (b.t - a.t).coerceAtLeast(1)).coerceIn(0f, 1f)
        var dr = b.rot - a.rot
        if (dr > 180f) dr -= 360f
        if (dr < -180f) dr += 360f
        return Key(t, a.x + (b.x - a.x) * k, a.y + (b.y - a.y) * k, a.w + (b.w - a.w) * k, a.h + (b.h - a.h) * k, a.rot + dr * k)
    }

    /** Põe na posição de [t] (para mostrar e editar). */
    fun moveTo(t: Long) {
        if (keys.isEmpty()) return
        val g = geoAt(t)
        x = g.x
        y = g.y
        w = g.w
        h = g.h
        rot = g.rot
    }

    /** Marca a posição atual em [t] (substitui a marca do mesmo quadro). */
    fun mark(t: Long) {
        keys.removeAll { kotlin.math.abs(it.t - t) <= KEY_NEAR_MS }
        val k = Key(t, x, y, w, h, rot)
        val i = keys.indexOfFirst { it.t > t }
        if (i < 0) keys.add(k) else keys.add(i, k)
    }

    fun shownIn(segId: Int) = segs?.contains(segId) ?: true

    /** Na tela em [outMs] (tempo do vídeo final); sem duração vai do começo dele até o fim. */
    fun activeAt(outMs: Long) = outMs >= startMs && (durMs <= 0 || outMs < startMs + durMs)

    /** Entra ou sai em algum momento (não fica o vídeo inteiro). */
    val timed get() = startMs > 0 || durMs > 0

    companion object {
        const val TEXT = 0
        const val RECT = 1
        const val OVAL = 2
        const val ARROW = 3
        const val IMAGE = 4
        const val LINE = 5
        const val HEART = 6
        const val STAR = 7
        const val CURVE = 8
        const val LENS = 9
        const val BLUR = 10
        const val PIXEL = 11

        /** Marcas a menos disto são o mesmo quadro. */
        const val KEY_NEAR_MS = 6L

        /** Efeitos no próprio vídeo, que acompanham o movimento quadro a quadro. */
        fun tracked(kind: Int) = kind == LENS || kind == BLUR || kind == PIXEL

        /** Formas com contorno (grossura ajustável). */
        fun stroked(kind: Int) = kind in setOf(RECT, OVAL, ARROW, LINE, HEART, STAR, CURVE)
        /** Ímã de forma perfeita (mesma medida nos dois lados). */
        fun squarish(kind: Int) = kind in setOf(RECT, OVAL, HEART, STAR, LENS)
        /** Têm cor. */
        fun colored(kind: Int) = kind != IMAGE && !tracked(kind)
    }
}

/** Cores (todas viram uma tabela de cores 3D, igual na prévia e no arquivo). */
data class ColorFx(
    val brightness: Int = 0, // -100..100
    val contrast: Int = 0, // -100..100
    val saturation: Int = 0, // -100..100
    val warmth: Int = 0, // -100..100
    val blacks: Int = 0, // -100..100 (ponto preto)
    val whites: Int = 0, // -100..100 (ponto branco)
    val shadows: Int = 0, // -100..100
    val red: Int = 0, // -100..100 (canal vermelho)
    val green: Int = 0, // -100..100 (canal verde)
    val blue: Int = 0, // -100..100 (canal azul)
    val preset: Int = PRESET_NONE,
    val invert: Boolean = false,
) {
    val isPlain get() = this == ColorFx()

    companion object {
        const val PRESET_NONE = 0
        const val PRESET_BW = 1
        const val PRESET_SEPIA = 2
        const val PRESET_VIVID = 3
        const val PRESET_COOL = 4
        const val PRESET_WARM = 5
        const val PRESET_FADED = 6
    }
}

/** O que vale sempre para o vídeo inteiro (o tamanho do quadro e a música). */
data class VideoFx(
    /** 0, 90, 180, 270 (sentido horário). */
    val rotation: Int = 0,
    /** Recorte em frações do quadro já girado (esq, cima, dir, baixo); null = sem recorte. */
    val crop: FloatArray? = null,
    val cropAspect: Int = 0,
    val musicUri: Uri? = null,
    val musicName: String? = null,
    val musicVolume: Int = 60,
) {
    val hasCrop get() = crop != null

    /** O corte rápido consegue (girar em 90° é só uma marca no arquivo). */
    val losslessOk get() = crop == null && musicUri == null

    fun sameAs(o: VideoFx) = rotation == o.rotation &&
        (crop?.contentEquals(o.crop) ?: (o.crop == null)) && cropAspect == o.cropAspect &&
        musicUri == o.musicUri && musicVolume == o.musicVolume

    override fun equals(other: Any?) = other is VideoFx && sameAs(other)
    override fun hashCode() = rotation * 31 + cropAspect
}

/** Como exportar. */
data class ExportOpts(
    /** 0 = original; senão o lado menor (1080, 720, 480). */
    val shortSide: Int = 0,
    /** 0 alta, 1 média, 2 baixa. */
    val quality: Int = 0,
    val hevc: Boolean = false,
    /** Vídeo HDR: converter para SDR (cores certas em outros aparelhos). */
    val toSdr: Boolean = true,
    /** Recodificar mesmo só com cortes (corte exato no quadro). */
    val precise: Boolean = false,
    /** Quadros por segundo do resultado (0 = como o original; só para menos). */
    val fps: Int = 0,
    /** Qualidade personalizada: taxa do vídeo em kbps (0 = pelos níveis de [quality]). */
    val videoKbps: Int = 0,
    /** Tamanho alvo do arquivo em MB (0 = desligado); manda na taxa do vídeo. */
    val targetMb: Float = 0f,
    /** Som: [AUDIO_KEEP], [AUDIO_MONO] ou [AUDIO_NONE]. */
    val audio: Int = AUDIO_KEEP,
    val audioKbps: Int = 128,
    /** Segundos entre quadros-chave. */
    val gopS: Int = 1,
) {
    /** Nada pedido que exija recodificar com outros ajustes (o corte exato pode copiar o resto). */
    val reencodeDefault get() = fps == 0 && quality == 0 && videoKbps == 0 && targetMb == 0f &&
        audio == AUDIO_KEEP && audioKbps == 128 && gopS == 1

    companion object {
        const val AUDIO_KEEP = 0
        const val AUDIO_MONO = 1
        const val AUDIO_NONE = 2
    }

    /** Ritmo final para um vídeo de [srcFps] quadros por segundo. */
    fun outFps(srcFps: Float): Float = if (fps > 0 && fps < srcFps) fps.toFloat() else srcFps
}
