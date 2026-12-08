package app.index.files.ui.video.edit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.Crop
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.effect.FrameDropEffect
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.SingleColorLut
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.google.common.collect.ImmutableList
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Monta a exportação recodificada (Media3 Transformer) e os efeitos da prévia. */
@UnstableApi
object Render {

    // ---- Tamanho e taxa ----

    /** Tamanho do quadro depois de girar e recortar (sem reduzir). */
    fun frameSize(info: VideoInfo, fx: VideoFx): Pair<Int, Int> {
        var w = info.width
        var h = info.height
        if (fx.rotation == 90 || fx.rotation == 270) w = h.also { h = w }
        fx.crop?.let { c ->
            w = (w * (c[2] - c[0])).roundToInt()
            h = (h * (c[3] - c[1])).roundToInt()
        }
        return w.coerceAtLeast(2) to h.coerceAtLeast(2)
    }

    /** Tamanho final (par, reduzido para o lado menor pedido). */
    fun outSize(info: VideoInfo, fx: VideoFx, opts: ExportOpts): Pair<Int, Int> {
        var (w, h) = frameSize(info, fx)
        // Só imagens: no máximo Full HD (fotos têm resoluções que o codificador não aceita).
        if (info.image && max(w, h) > 1920) {
            val k = 1920.0 / max(w, h)
            w = (w * k).roundToInt()
            h = (h * k).roundToInt()
        }
        val short = min(w, h)
        if (opts.shortSide in 1 until short) {
            val k = opts.shortSide.toDouble() / short
            w = (w * k).roundToInt()
            h = (h * k).roundToInt()
        }
        return (w and 1.inv()).coerceAtLeast(2) to (h and 1.inv()).coerceAtLeast(2)
    }

    /**
     * Taxa de vídeo (bits/s) para o tamanho, os quadros por segundo e a qualidade. Também é o que
     * o codificador recebe, então a estimativa acompanha o arquivo de verdade.
     */
    fun videoBitrate(src: VideoInfo, w: Int, h: Int, outFps: Float, quality: Int, hevc: Boolean): Int {
        val px = w.toDouble() * h / (1920.0 * 1080.0)
        val srcFps = src.fps.coerceAtLeast(1f)
        val base = doubleArrayOf(14e6, 8e6, 3.5e6)[quality.coerceIn(0, 2)]
        var b = base * px.pow(0.8) * (srcFps / 30f).coerceIn(0.8f, 2f)
        if (hevc) b *= 0.6
        // Não passa da taxa do original no mesmo tamanho e formato (só ficaria maior, sem ganhar qualidade).
        if (src.bitrate > 0 && !src.image) {
            val srcPx = (src.width.toDouble() * src.height).coerceAtLeast(1.0)
            var cap = src.bitrate * 0.95 * min(1.0, w.toDouble() * h / srcPx).pow(0.8)
            val srcHevc = src.videoMime == MimeTypes.VIDEO_H265
            if (srcHevc && !hevc) cap *= 1.6 else if (!srcHevc && hevc) cap *= 0.65
            b = min(b, cap)
        }
        // Menos quadros por segundo: menos dados (cada quadro custa um pouco mais, por isso não é linear).
        b *= (outFps / srcFps).toDouble().coerceIn(0.01, 1.0).pow(0.85)
        return b.toInt().coerceAtLeast(40_000)
    }

    const val AUDIO_BITRATE = 128_000

    /** Taxa do som no resultado (0 = sem som). */
    fun audioBitrate(clips: List<Clip>, fx: VideoFx, opts: ExportOpts): Int {
        if (opts.audio == ExportOpts.AUDIO_NONE) return 0
        val parts = clips.flatMap { it.keep() }
        if (parts.all { it.seg.fx.mute } && fx.musicUri == null) return 0
        return opts.audioKbps * 1000
    }

    /** Taxa do vídeo para estas opções: tamanho alvo, personalizada ou pelos níveis de qualidade. */
    fun videoBitrateFor(clips: List<Clip>, fx: VideoFx, opts: ExportOpts): Int {
        val first = base(clips)
        val (ow, oh) = outSize(first, fx, opts)
        val keepHdr = clips.any { it.info.hdr } && !opts.toSdr
        if (opts.targetMb > 0f) {
            val durS = (clips.flatMap { it.keep() }.sumOf { it.outMs } / 1000.0).coerceAtLeast(0.1)
            // Um pouco de folga para o contêiner.
            val total = opts.targetMb * 1_000_000.0 * 8 * 0.96
            val a = audioBitrate(clips, fx, opts) * durS
            val v = (total - a) / durS
            // O codificador passa do pedido em taxas muito baixas: pede menos para caber no alvo.
            val fps = opts.outFps(first.fps)
            var ask = v
            repeat(3) { ask = v / overshoot(ask, ow, oh, fps) }
            return ask.toInt().coerceAtLeast(40_000)
        }
        if (opts.videoKbps > 0) return opts.videoKbps * 1000
        return videoBitrate(first, ow, oh, opts.outFps(first.fps), opts.quality, opts.hevc || keepHdr)
    }

    /**
     * Quanto o codificador passa da taxa pedida, pelos bits por pixel de cada quadro. Medido no
     * Tab S7+: 480p a ~106 kbps (0,009 bit/pixel) saiu ~25% acima; em taxas normais fica perto
     * do pedido.
     */
    fun overshoot(bps: Double, w: Int, h: Int, fps: Float): Double {
        val bpp = bps / (w.toDouble() * h * fps.coerceAtLeast(1f))
        val lo = 0.01; val hi = 0.08
        val k = ((bpp - lo) / (hi - lo)).coerceIn(0.0, 1.0)
        return 1.28 + (1.04 - 1.28) * k
    }

    /**
     * Taxa que o codificador usa de verdade no Android 13+ (qualidade mínima na taxa variável,
     * "VQApply"): abaixo do piso da resolução ele sobe para o piso + 20%, e perto do piso ainda
     * acrescenta um pouco. Valores lidos do registro do Tab S7+ (bits por pixel por segundo:
     * 1080p 1,90; 720p 2,25; 540p 2,65; 480p 3,00; menor que 640×480 sem piso).
     */
    fun deviceBitrate(want: Int, w: Int, h: Int): Int {
        if (Build.VERSION.SDK_INT < 33) return want
        val px = w.toLong() * h
        val bpp = when {
            px >= 1920L * 1080 -> 1.90
            px >= 1280L * 720 -> 2.25
            px >= 960L * 540 -> 2.65
            px >= 640L * 480 -> 3.00
            else -> 0.0
        }
        if (bpp == 0.0) return want
        val floor = px * bpp
        return when {
            want < floor -> floor * 1.2
            want < floor * 1.75 -> want + 0.2 * floor * (1 - (want - floor) / (0.75 * floor))
            else -> want.toDouble()
        }.toInt()
    }

    /** Taxa que o vídeo deve ter de verdade (com o piso do aparelho). */
    fun effectiveVideoBitrate(clips: List<Clip>, fx: VideoFx, opts: ExportOpts): Int {
        val first = base(clips)
        val (ow, oh) = outSize(first, fx, opts)
        return deviceBitrate(videoBitrateFor(clips, fx, opts), ow, oh)
    }

    /** Mistura todos os canais num só (mono), qualquer que seja a entrada. */
    private fun monoMixer(): AudioProcessor = ChannelMixingAudioProcessor().apply {
        for (n in 1..8) putChannelMixingMatrix(ChannelMixingMatrix(n, 1, FloatArray(n) { 1f / n }))
    }

    // ---- Cores ----

    /** Aplica as cores a [rgb] (0 a 1), no lugar. */
    fun color(c: ColorFx, rgb: FloatArray) {
        var r = rgb[0]
        var g = rgb[1]
        var b = rgb[2]
        if (c.invert) {
            r = 1 - r; g = 1 - g; b = 1 - b
        }
        // Pontos preto e branco.
        val lo = -c.blacks / 100f * 0.15f
        val hi = 1f - c.whites / 100f * 0.15f
        fun lv(v: Float) = ((v - lo) / (hi - lo))
        r = lv(r); g = lv(g); b = lv(b)
        // Sombras: mexe sobretudo nos tons escuros.
        if (c.shadows != 0) {
            val k = c.shadows / 100f * 1.2f
            fun sh(v: Float): Float {
                val x = v.coerceIn(0f, 1f)
                return v + k * x * (1 - x) * (1 - x) * (1 - x) * 1.6f
            }
            r = sh(r); g = sh(g); b = sh(b)
        }
        // Brilho (curva de gama) e contraste.
        if (c.brightness != 0) {
            val gm = exp(-c.brightness / 100.0 * 0.8).toFloat()
            fun br(v: Float) = v.coerceIn(0f, 1f).toDouble().pow(gm.toDouble()).toFloat()
            r = br(r); g = br(g); b = br(b)
        }
        if (c.contrast != 0) {
            val k = if (c.contrast > 0) 1 + c.contrast / 100f * 1.2f else 1 + c.contrast / 100f * 0.8f
            r = (r - 0.5f) * k + 0.5f; g = (g - 0.5f) * k + 0.5f; b = (b - 0.5f) * k + 0.5f
        }
        // Temperatura.
        if (c.warmth != 0) {
            val k = c.warmth / 100f * 0.1f
            r += k; b -= k
        }
        // Canais R, G e B: mais ou menos de cada cor (ganho sobre o canal).
        if (c.red != 0) r *= 1 + c.red / 100f * 0.5f
        if (c.green != 0) g *= 1 + c.green / 100f * 0.5f
        if (c.blue != 0) b *= 1 + c.blue / 100f * 0.5f
        var sat = 1 + c.saturation / 100f
        when (c.preset) {
            ColorFx.PRESET_BW -> sat = 0f
            ColorFx.PRESET_VIVID -> {
                sat *= 1.35f
                r = (r - 0.5f) * 1.1f + 0.5f; g = (g - 0.5f) * 1.1f + 0.5f; b = (b - 0.5f) * 1.1f + 0.5f
            }
            ColorFx.PRESET_COOL -> { r -= 0.04f; b += 0.07f }
            ColorFx.PRESET_WARM -> { r += 0.07f; b -= 0.05f }
            ColorFx.PRESET_FADED -> {
                sat *= 0.75f
                r = 0.08f + r * 0.86f; g = 0.08f + g * 0.86f; b = 0.08f + b * 0.86f
            }
        }
        val y = 0.299f * r + 0.587f * g + 0.114f * b
        r = y + (r - y) * sat; g = y + (g - y) * sat; b = y + (b - y) * sat
        if (c.preset == ColorFx.PRESET_SEPIA) {
            val yy = (0.299f * r + 0.587f * g + 0.114f * b).coerceIn(0f, 1f)
            r = yy * 1.07f + 0.05f; g = yy * 0.92f + 0.03f; b = yy * 0.72f
        }
        rgb[0] = r.coerceIn(0f, 1f)
        rgb[1] = g.coerceIn(0f, 1f)
        rgb[2] = b.coerceIn(0f, 1f)
    }

    private val cubes = object : LinkedHashMap<ColorFx, Array<Array<IntArray>>>(8, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<ColorFx, Array<Array<IntArray>>>?) = size > 6
    }

    /** Tabela 3D (33³) das cores: [R][G][B] → ARGB (nova a cada uso; a tabela fica guardada). */
    fun lut(c: ColorFx): SingleColorLut = SingleColorLut.createFromCube(cube(c))

    fun cube(c: ColorFx): Array<Array<IntArray>> {
        return synchronized(cubes) { cubes[c] } ?: run {
            val n = 33
            val t = FloatArray(3)
            Array(n) { ri ->
                Array(n) { gi ->
                    IntArray(n) { bi ->
                        t[0] = ri / (n - 1f); t[1] = gi / (n - 1f); t[2] = bi / (n - 1f)
                        color(c, t)
                        (0xFF shl 24) or ((t[0] * 255).roundToInt() shl 16) or ((t[1] * 255).roundToInt() shl 8) or (t[2] * 255).roundToInt()
                    }
                }
            }.also { synchronized(cubes) { cubes[c] = it } }
        }
    }

    // ---- Efeitos ----

    /**
     * Giro e espelho de um trecho, dentro do quadro do vídeo (mesmo tamanho na entrada e na
     * saída): o trecho girado em 90° fica encaixado, com faixas. Os valores podem mudar entre
     * quadros (prévia).
     */
    class SegTransform(rotation: Int = 0, flipH: Boolean = false, flipV: Boolean = false) : MatrixTransformation {
        @Volatile var rotation = rotation
        @Volatile var flipH = flipH
        @Volatile var flipV = flipV
        private var w = 1f
        private var h = 1f

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            w = inputWidth.toFloat()
            h = inputHeight.toFloat()
            return Size(inputWidth, inputHeight)
        }

        override fun getMatrix(presentationTimeUs: Long): Matrix {
            val r = rotation
            val turned = r % 180 == 90
            val rw = if (turned) h else w
            val rh = if (turned) w else h
            val s = minOf(w / rw, h / rh)
            return Matrix().apply {
                // NDC → pixels, gira (horário), espelha e volta para NDC encaixando no quadro.
                setScale(w / 2, h / 2)
                postRotate(-r.toFloat())
                postScale(if (flipH) -1f else 1f, if (flipV) -1f else 1f)
                postScale(2 * s / w, 2 * s / h)
            }
        }

        override fun isNoOp(inputWidth: Int, inputHeight: Int) = false
    }

    /** Girar, espelhar, recortar e cores (na mesma ordem na prévia e no arquivo). */
    fun visual(fx: VideoFx, s: SegFx, withCrop: Boolean): MutableList<Effect> {
        val out = ArrayList<Effect>()
        if (fx.rotation != 0) {
            // No Media3 o ângulo positivo gira no sentido anti-horário.
            out.add(ScaleAndRotateTransformation.Builder().setRotationDegrees((360 - fx.rotation).toFloat()).build())
        }
        if (s.flipH || s.flipV || s.rotation != 0) out.add(SegTransform(s.rotation, s.flipH, s.flipV))
        val c = fx.crop
        if (withCrop && c != null) {
            out.add(Crop(-1 + 2 * c[0], -1 + 2 * c[2], 1 - 2 * c[3], 1 - 2 * c[1]))
        }
        if (!s.color.isPlain) out.add(lut(s.color))
        return out
    }

    private class ConstantSpeed(val speed: Float) : SpeedProvider {
        override fun getSpeed(timeUs: Long) = speed
        override fun getNextSpeedChangeTimeUs(timeUs: Long) = C.TIME_UNSET
    }

    /** Volume (0 a 2) em PCM de 16 bits ou float. */
    class Gain(private val gain: Float) : BaseAudioProcessor() {
        override fun onConfigure(f: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
            if (f.encoding != C.ENCODING_PCM_16BIT && f.encoding != C.ENCODING_PCM_FLOAT) {
                throw AudioProcessor.UnhandledAudioFormatException(f)
            }
            return f
        }

        override fun queueInput(input: ByteBuffer) {
            val n = input.remaining()
            if (n == 0) return
            val out = replaceOutputBuffer(n).order(ByteOrder.nativeOrder())
            input.order(ByteOrder.nativeOrder())
            if (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) {
                while (input.remaining() >= 4) out.putFloat((input.float * gain).coerceIn(-1f, 1f))
            } else {
                while (input.remaining() >= 2) out.putShort((input.short * gain).roundToInt().coerceIn(-32768, 32767).toShort())
            }
            out.flip()
        }
    }

    /** Partes seguidas do mesmo arquivo, com os mesmos efeitos e textos, viram uma só. */
    private class Run(val clip: Clip, var r: LongRange, val seg: Seg, val key: String, val outStart: Long)

    /**
     * [cuts]: momentos do vídeo final em que um texto ou forma entra ou sai; as partes são
     * divididas ali para cada pedaço ter um conjunto fixo (desenhado uma vez).
     */
    private fun runs(clips: List<Clip>, overlayKey: (Seg, Long) -> String, cuts: LongArray): List<Run> {
        val out = ArrayList<Run>()
        var at = 0L
        for (c in clips) for (p in c.keep()) {
            val sp = p.seg.fx.speed
            val outLen = p.outMs
            // Pontos de divisão dentro desta parte (em ms do arquivo).
            val bounds = ArrayList<Long>()
            bounds.add(p.r.first)
            for (t in cuts) if (t > at && t < at + outLen) {
                val s = p.r.first + ((t - at) * sp).toLong()
                if (s > bounds.last() && s <= p.r.last) bounds.add(s)
            }
            for (i in bounds.indices) {
                val a = bounds[i]
                val b = if (i + 1 < bounds.size) bounds[i + 1] - 1 else p.r.last
                val k = overlayKey(p.seg, at + ((a - p.r.first) / sp).toLong())
                val last = out.lastOrNull()
                if (last != null && last.clip === c && last.r.last + 1 == a && last.seg.fx == p.seg.fx && last.key == k) {
                    last.r = last.r.first..b
                } else out.add(Run(c, a..b, p.seg, k, at + ((a - p.r.first) / sp).toLong()))
            }
            at += outLen
        }
        return out
    }

    /**
     * Uma composição com os clipes (partes mantidas em ordem, cada uma com os efeitos do seu
     * trecho) e a música. [overlay]: textos e formas do trecho já desenhados no tamanho final;
     * [overlayKey]: igual para trechos com os mesmos textos (as partes vizinhas iguais se juntam).
     */
    /** O clipe que define o tamanho e o ritmo do resultado: o primeiro vídeo (ou a primeira imagem). */
    fun base(clips: List<Clip>): VideoInfo = (clips.firstOrNull { !it.info.image } ?: clips.first()).info

    fun composition(
        clips: List<Clip>, fx: VideoFx, opts: ExportOpts, overlay: (Seg, Long) -> Bitmap?, overlayKey: (Seg, Long) -> String = { _, _ -> "" },
        audioOnly: Boolean = false, bare: Boolean = false, cuts: LongArray = LongArray(0),
        /** Lupas, desfoques e pixelados do trecho no momento dado (ms do vídeo final); null = nenhum. */
        lenses: (Seg) -> ((Long) -> List<Lens>)? = { null },
    ): Composition {
        val first = base(clips)
        val (ow, oh) = outSize(first, fx, opts)
        val anyAudio = clips.any { it.info.hasAudio }
        val parts = runs(clips, overlayKey, cuts)
        val noSound = !audioOnly && opts.audio == ExportOpts.AUDIO_NONE
        val allMuted = parts.all { it.seg.fx.mute } || noSound
        val mono = opts.audio == ExportOpts.AUDIO_MONO
        val items = ArrayList<EditedMediaItem>()
        for (run in parts) {
            val sf = run.seg.fx
            val still = run.clip.info.image
            val mi = if (still) {
                // Imagem: aparece pelo tempo do trecho (sem velocidade).
                MediaItem.Builder().setUri(run.clip.src.uri).setImageDurationMs(run.r.last + 1 - run.r.first).build()
            } else MediaItem.Builder().setUri(run.clip.src.uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(run.r.first)
                        .setEndPositionMs(run.r.last + 1)
                        .build(),
                ).build()
            val audio = ArrayList<AudioProcessor>()
            val video = ArrayList<Effect>()
            if (!audioOnly && !bare) {
                video.addAll(visual(fx, sf, true))
                // Menos quadros por segundo: descarta os que sobram (imagens já saem no ritmo certo).
                if (!still && opts.fps > 0 && opts.fps < run.clip.info.fps - 0.5f) video.add(FrameDropEffect.createDefaultFrameDropEffect(opts.fps.toFloat()))
                // Tamanho final igual para todos os clipes (os de outro formato ficam com faixas).
                video.add(Presentation.createForWidthAndHeight(ow, oh, Presentation.LAYOUT_SCALE_TO_FIT))
                lenses(run.seg)?.let { at ->
                    // Os quadros aqui ainda estão no ritmo do arquivo (a velocidade vem depois).
                    val sp = if (still) 1f else sf.speed
                    val start = run.outStart
                    video.add(LensEffect(timed = { us -> at(start + (us / 1000f / sp).toLong()) }))
                }
                overlay(run.seg, run.outStart)?.let {
                    video.add(OverlayEffect(ImmutableList.of<TextureOverlay>(BitmapOverlay.createStaticBitmapOverlay(it))))
                }
            }
            // Sem som só neste trecho: volume zero (a faixa de som continua).
            if (!allMuted) {
                val g = if (sf.mute) 0 else sf.volume
                if (g != 100) audio.add(Gain(g / 100f))
            }
            if (sf.speed100 != 100 && !still) {
                val p = Effects.createExperimentalSpeedChangingEffect(ConstantSpeed(sf.speed))
                audio.add(p.first)
                if (!audioOnly) video.add(p.second)
            }
            if (mono && !allMuted) audio.add(monoMixer())
            items.add(
                EditedMediaItem.Builder(mi)
                    .apply { if (still) setFrameRate(opts.outFps(first.fps).roundToInt().coerceIn(1, 60)) }
                    .setRemoveAudio(allMuted && !audioOnly)
                    .setRemoveVideo(audioOnly)
                    .setEffects(Effects(audio, video))
                    .build(),
            )
        }
        val main = EditedMediaItemSequence.Builder(items)
            .experimentalSetForceAudioTrack(!allMuted && anyAudio && clips.any { !it.info.hasAudio })
            .build()
        val seqs = arrayListOf(main)
        val music = fx.musicUri
        if (music != null && !audioOnly && !noSound) {
            val mAudio = arrayListOf<AudioProcessor>(Gain(fx.musicVolume / 100f))
            if (mono) mAudio.add(monoMixer())
            val m = EditedMediaItem.Builder(MediaItem.fromUri(music))
                .setRemoveVideo(true)
                .setEffects(Effects(mAudio, emptyList()))
                .build()
            seqs.add(EditedMediaItemSequence.Builder(m).setIsLooping(true).build())
        }
        val hdr = clips.any { it.info.hdr }
        return Composition.Builder(seqs)
            .setHdrMode(
                when {
                    !hdr || !opts.toSdr -> Composition.HDR_MODE_KEEP_HDR
                    Build.VERSION.SDK_INT >= 29 -> Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL
                    else -> Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_MEDIACODEC
                },
            )
            .build()
    }

    fun transformer(ctx: Context, clips: List<Clip>, fx: VideoFx, opts: ExportOpts, trimOptimized: Boolean, listener: Transformer.Listener): Transformer {
        val first = base(clips)
        val (ow, oh) = outSize(first, fx, opts)
        val keepHdr = clips.any { it.info.hdr } && !opts.toSdr
        val hevc = opts.hevc || keepHdr
        val vb = videoBitrateFor(clips, fx, opts)
        val enc = DefaultEncoderFactory.Builder(ctx.applicationContext)
            .setRequestedVideoEncoderSettings(
                VideoEncoderSettings.Builder().setBitrate(vb).setiFrameIntervalSeconds(opts.gopS.toFloat())
                    .build(),
            )
            .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(opts.audioKbps * 1000).build())
            .setEnableFallback(true)
            .build()
        // Taxa abaixo do piso do Android 13+: codificador com taxa constante (senão o arquivo
        // sai maior que o original, mesmo em resolução menor).
        val factory = if (!keepHdr && deviceBitrate(vb, ow, oh) > vb) {
            ConstantRateEncoderFactory(ctx, enc, vb, opts.gopS.toFloat())
        } else enc
        return Transformer.Builder(ctx.applicationContext)
            .setVideoMimeType(if (hevc) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(factory)
            .experimentalSetTrimOptimizationEnabled(trimOptimized)
            .addListener(listener)
            .build()
    }

    /** Estimativa do arquivo final em bytes (recodificado). */
    fun estimate(clips: List<Clip>, fx: VideoFx, opts: ExportOpts): Long {
        val first = base(clips)
        val (ow, oh) = outSize(first, fx, opts)
        val keepHdr = clips.any { it.info.hdr } && !opts.toSdr
        val vb = videoBitrateFor(clips, fx, opts)
        val parts = clips.flatMap { it.keep() }
        val durS = parts.sumOf { it.outMs } / 1000.0
        val ab = audioBitrate(clips, fx, opts)
        val real = vb * overshoot(vb.toDouble(), ow, oh, opts.outFps(first.fps))
        return ((real + ab) * durS / 8 * 1.03).toLong()
    }
}
