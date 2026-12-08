package app.index.files.ui.video.edit

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import android.text.format.Formatter
import java.util.Locale

/** Informações de um clipe: arquivo, cada faixa (vídeo, som, legenda) e metadados. */
object VideoDetails {

    class Section(val title: String, val rows: List<Pair<String, String>>)

    fun read(ctx: Context, src: VideoSrc, info: VideoInfo): List<Section> {
        val out = ArrayList<Section>()
        val file = ArrayList<Pair<String, String>>()
        file += "Nome" to src.name
        if (src.size > 0) file += "Tamanho" to "${Formatter.formatFileSize(ctx, src.size)} (${"%,d".format(src.size)} bytes)"
        file += "Duração" to time(info.durationMs)
        file += "Tela" to "${info.width} × ${info.height}" + if (info.rotation != 0) " (girado ${info.rotation}°)" else ""
        if (info.bitrate > 0) file += "Taxa total" to kbps(info.bitrate)
        src.item?.id?.takeIf { it.startsWith("/") }?.let { p -> file += "Caminho" to p }
        val meta = ArrayList<Pair<String, String>>()
        runCatching {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(ctx, src.uri)
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)?.let { file += "Contêiner" to it }
                for ((k, name) in META) r.extractMetadata(k)?.takeIf { it.isNotBlank() }?.let { meta += name to it }
            } finally {
                runCatching { r.release() }
            }
        }
        out += Section("Arquivo", file)

        runCatching {
            val ex = MediaExtractor()
            try {
                ex.setDataSource(ctx, src.uri, null)
                for (i in 0 until ex.trackCount) {
                    val f = ex.getTrackFormat(i)
                    val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                    val kind = when {
                        mime.startsWith("video/") -> "Vídeo"
                        mime.startsWith("audio/") -> "Som"
                        mime.startsWith("text/") || mime.contains("subrip") || mime.contains("vtt") -> "Legenda"
                        else -> "Outra"
                    }
                    out += Section("Faixa ${i + 1} · $kind", track(f, mime))
                }
            } finally {
                ex.release()
            }
        }
        if (meta.isNotEmpty()) out += Section("Metadados", meta)
        return out
    }

    private fun track(f: MediaFormat, mime: String): List<Pair<String, String>> {
        val rows = ArrayList<Pair<String, String>>()
        val used = HashSet<String>()
        fun int(k: String) = if (f.containsKey(k)) runCatching { f.getInteger(k) }.getOrNull() else null
        fun long(k: String) = if (f.containsKey(k)) runCatching { f.getLong(k) }.getOrNull() else null
        fun num(k: String): Float? = if (!f.containsKey(k)) null else
            runCatching { f.getInteger(k).toFloat() }.getOrNull() ?: runCatching { f.getFloat(k) }.getOrNull()
        fun str(k: String) = if (f.containsKey(k)) runCatching { f.getString(k) }.getOrNull() else null
        rows += "Codec" to (CODECS[mime]?.let { "$it ($mime)" } ?: mime); used += MediaFormat.KEY_MIME
        int(MediaFormat.KEY_PROFILE)?.let { rows += "Perfil" to it.toString(); used += MediaFormat.KEY_PROFILE }
        int(MediaFormat.KEY_LEVEL)?.let { rows += "Nível" to it.toString(); used += MediaFormat.KEY_LEVEL }
        val w = int(MediaFormat.KEY_WIDTH); val h = int(MediaFormat.KEY_HEIGHT)
        if (w != null && h != null) { rows += "Resolução" to "$w × $h"; used += MediaFormat.KEY_WIDTH; used += MediaFormat.KEY_HEIGHT }
        num(MediaFormat.KEY_FRAME_RATE)?.let { rows += "Quadros por segundo" to fmt(it); used += MediaFormat.KEY_FRAME_RATE }
        int(MediaFormat.KEY_BIT_RATE)?.let { rows += "Taxa" to kbps(it); used += MediaFormat.KEY_BIT_RATE }
        int(MediaFormat.KEY_CHANNEL_COUNT)?.let { rows += "Canais" to channels(it); used += MediaFormat.KEY_CHANNEL_COUNT }
        int(MediaFormat.KEY_SAMPLE_RATE)?.let { rows += "Amostragem" to "$it Hz"; used += MediaFormat.KEY_SAMPLE_RATE }
        int("bits-per-sample")?.let { rows += "Bits por amostra" to it.toString(); used += "bits-per-sample" }
        str(MediaFormat.KEY_LANGUAGE)?.takeIf { it != "und" }?.let { rows += "Idioma" to (Locale.forLanguageTag(it).displayLanguage.ifBlank { it }); used += MediaFormat.KEY_LANGUAGE }
        long(MediaFormat.KEY_DURATION)?.let { rows += "Duração" to time(it / 1000); used += MediaFormat.KEY_DURATION }
        int(MediaFormat.KEY_ROTATION)?.takeIf { it != 0 }?.let { rows += "Rotação" to "$it°"; used += MediaFormat.KEY_ROTATION }
        int(MediaFormat.KEY_COLOR_STANDARD)?.let { rows += "Cores" to (STANDARD[it] ?: it.toString()); used += MediaFormat.KEY_COLOR_STANDARD }
        int(MediaFormat.KEY_COLOR_TRANSFER)?.let { rows += "Transferência" to (TRANSFER[it] ?: it.toString()); used += MediaFormat.KEY_COLOR_TRANSFER }
        int(MediaFormat.KEY_COLOR_RANGE)?.let { rows += "Faixa de cores" to (if (it == 1) "Completa" else if (it == 2) "Limitada" else it.toString()); used += MediaFormat.KEY_COLOR_RANGE }
        int(MediaFormat.KEY_MAX_INPUT_SIZE)?.let { used += MediaFormat.KEY_MAX_INPUT_SIZE }
        // O resto, como o arquivo informa (Android 10+ lista todas as chaves).
        if (Build.VERSION.SDK_INT >= 29) {
            for (k in f.keys.sorted()) {
                if (k in used || k.startsWith("csd-")) continue
                val v = runCatching {
                    when (f.getValueTypeForKey(k)) {
                        MediaFormat.TYPE_INTEGER -> f.getInteger(k).toString()
                        MediaFormat.TYPE_LONG -> f.getLong(k).toString()
                        MediaFormat.TYPE_FLOAT -> fmt(f.getFloat(k))
                        MediaFormat.TYPE_STRING -> f.getString(k)
                        MediaFormat.TYPE_BYTE_BUFFER -> f.getByteBuffer(k)?.let { "${it.remaining()} bytes" }
                        else -> null
                    }
                }.getOrNull() ?: continue
                rows += k to v
            }
        }
        return rows
    }

    fun time(ms: Long): String {
        val s = ms / 1000
        val base = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        return "$base.%03d".format(ms % 1000)
    }

    private fun kbps(b: Int) = if (b >= 1_000_000) "${fmt(b / 1_000_000f)} Mbps" else "${b / 1000} kbps"
    private fun fmt(v: Float) = if (v == v.toInt().toFloat()) v.toInt().toString() else String.format(Locale.getDefault(), "%.3f", v).trimEnd('0').trimEnd(',', '.')
    private fun channels(n: Int) = when (n) { 1 -> "1 (mono)"; 2 -> "2 (estéreo)"; 6 -> "6 (5.1)"; 8 -> "8 (7.1)"; else -> n.toString() }

    private val CODECS = mapOf(
        "video/avc" to "H.264", "video/hevc" to "H.265", "video/x-vnd.on2.vp8" to "VP8", "video/x-vnd.on2.vp9" to "VP9",
        "video/av01" to "AV1", "video/mp4v-es" to "MPEG-4", "video/3gpp" to "H.263", "video/mpeg2" to "MPEG-2",
        "video/dolby-vision" to "Dolby Vision", "audio/mp4a-latm" to "AAC", "audio/mpeg" to "MP3", "audio/opus" to "Opus",
        "audio/vorbis" to "Vorbis", "audio/flac" to "FLAC", "audio/ac3" to "AC-3", "audio/eac3" to "E-AC-3",
        "audio/raw" to "PCM", "audio/3gpp" to "AMR-NB", "audio/amr-wb" to "AMR-WB",
    )
    private val STANDARD = mapOf(1 to "BT.709", 2 to "BT.601 PAL", 4 to "BT.601 NTSC", 6 to "BT.2020")
    private val TRANSFER = mapOf(1 to "Linear", 3 to "SDR", 6 to "HDR10 (PQ)", 7 to "HLG")

    private val META = listOf(
        MediaMetadataRetriever.METADATA_KEY_TITLE to "Título",
        MediaMetadataRetriever.METADATA_KEY_ARTIST to "Artista",
        MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST to "Artista do álbum",
        MediaMetadataRetriever.METADATA_KEY_ALBUM to "Álbum",
        MediaMetadataRetriever.METADATA_KEY_AUTHOR to "Autor",
        MediaMetadataRetriever.METADATA_KEY_COMPOSER to "Compositor",
        MediaMetadataRetriever.METADATA_KEY_WRITER to "Escritor",
        MediaMetadataRetriever.METADATA_KEY_GENRE to "Gênero",
        MediaMetadataRetriever.METADATA_KEY_YEAR to "Ano",
        MediaMetadataRetriever.METADATA_KEY_DATE to "Data",
        MediaMetadataRetriever.METADATA_KEY_LOCATION to "Local (GPS)",
        MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE to "Quadros na gravação",
        MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER to "Faixa",
        MediaMetadataRetriever.METADATA_KEY_NUM_TRACKS to "Número de faixas",
    )
}
