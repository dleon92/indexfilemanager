package app.index.files.ui.audio.edit

import android.media.MediaMetadataRetriever
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * MP3 por dentro: tags ID3 e quadros. Permite cortar sem regravar o áudio (só copia os
 * quadros mantidos) e gravar as tags de volta no arquivo novo.
 */
object Mp3File {

    class Frame(val pos: Long, val len: Int, val samples: Int)

    class Parsed(
        /** Tag ID3v2 inteira (bytes), ou vazio. */
        val id3v2: ByteArray,
        /** Tag ID3v1 (128 bytes no fim), ou null. */
        val id3v1: ByteArray?,
        /** Quadro Xing/Info (não é áudio), ou null. */
        val tagFrame: Frame?,
        val frames: List<Frame>,
        val sampleRate: Int,
    )

    private val BR_V1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
    private val BR_V2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)

    /** Cabeçalho de quadro de Layer III: (tamanho, amostras, taxa) ou null. */
    private fun header(b0: Int, b1: Int, b2: Int): Triple<Int, Int, Int>? {
        if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) return null
        val ver = (b1 shr 3) and 3 // 0 = 2.5, 2 = 2, 3 = 1
        val layer = (b1 shr 1) and 3
        if (ver == 1 || layer != 1) return null
        val bri = (b2 shr 4) and 15
        val sri = (b2 shr 2) and 3
        if (bri == 0 || bri == 15 || sri == 3) return null
        val pad = (b2 shr 1) and 1
        val rates = when (ver) {
            3 -> intArrayOf(44100, 48000, 32000)
            2 -> intArrayOf(22050, 24000, 16000)
            else -> intArrayOf(11025, 12000, 8000)
        }
        val sr = rates[sri]
        val v1 = ver == 3
        val br = (if (v1) BR_V1 else BR_V2)[bri] * 1000
        val len = (if (v1) 144 else 72) * br / sr + pad
        return Triple(len, if (v1) 1152 else 576, sr)
    }

    /** Lê a estrutura; null = não é um MP3 Layer III que dê para cortar quadro a quadro. */
    fun parse(f: File): Parsed? {
        RandomAccessFile(f, "r").use { raf ->
            val size = raf.length()
            var pos = 0L
            var id3v2 = ByteArray(0)
            val h = ByteArray(10)
            // Pode haver mais de uma ID3v2 seguida; junta todas.
            val tags = ByteArrayOutputStream()
            while (pos + 10 <= size) {
                raf.seek(pos)
                raf.readFully(h)
                if (h[0] != 'I'.code.toByte() || h[1] != 'D'.code.toByte() || h[2] != '3'.code.toByte()) break
                val len = ((h[6].toInt() and 0x7F) shl 21) or ((h[7].toInt() and 0x7F) shl 14) or
                    ((h[8].toInt() and 0x7F) shl 7) or (h[9].toInt() and 0x7F)
                val total = 10 + len + (if ((h[5].toInt() and 0x10) != 0) 10 else 0)
                if (pos + total > size) return null
                val t = ByteArray(total)
                raf.seek(pos)
                raf.readFully(t)
                tags.write(t)
                pos += total
            }
            id3v2 = tags.toByteArray()
            var end = size
            var id3v1: ByteArray? = null
            if (size >= 128) {
                val t = ByteArray(128)
                raf.seek(size - 128)
                raf.readFully(t)
                if (t[0] == 'T'.code.toByte() && t[1] == 'A'.code.toByte() && t[2] == 'G'.code.toByte()) {
                    id3v1 = t
                    end = size - 128
                }
            }
            // Quadros: lê em blocos e anda de cabeçalho em cabeçalho (ressincroniza no lixo).
            val frames = ArrayList<Frame>()
            var rate = 0
            var tagFrame: Frame? = null
            val block = ByteArray(4)
            var misses = 0
            while (pos + 4 <= end) {
                raf.seek(pos)
                raf.readFully(block)
                val hd = header(block[0].toInt() and 0xFF, block[1].toInt() and 0xFF, block[2].toInt() and 0xFF)
                if (hd == null || pos + hd.first > end) {
                    // Lixo entre quadros: procura o próximo (desiste se for muito).
                    pos++
                    if (++misses > 64 * 1024) break
                    continue
                }
                misses = 0
                if (rate == 0) rate = hd.third
                if (hd.third != rate) {
                    pos++
                    continue
                }
                val fr = Frame(pos, hd.first, hd.second)
                if (frames.isEmpty() && tagFrame == null && isTagFrame(raf, fr, block[1].toInt(), block[3].toInt())) {
                    tagFrame = fr
                } else {
                    frames.add(fr)
                }
                pos += hd.first
            }
            if (frames.size < 2 || rate == 0) return null
            return Parsed(id3v2, id3v1, tagFrame, frames, rate)
        }
    }

    /** Offset do "Xing"/"Info" dentro do quadro (depende da versão e de ser mono). */
    private fun xingOffset(b1: Int, b3: Int): Int {
        val v1 = ((b1 shr 3) and 3) == 3
        val mono = ((b3 shr 6) and 3) == 3
        return 4 + if (v1) (if (mono) 17 else 32) else (if (mono) 9 else 17)
    }

    private fun isTagFrame(raf: RandomAccessFile, f: Frame, b1: Int, b3: Int): Boolean {
        val off = xingOffset(b1, b3)
        if (off + 4 > f.len) return false
        val t = ByteArray(4)
        raf.seek(f.pos + off)
        raf.readFully(t)
        val s = String(t, Charsets.ISO_8859_1)
        return s == "Xing" || s == "Info"
    }

    /**
     * Copia para [out] só os quadros que começam dentro de [keep] (em amostras), com as tags do
     * original. O quadro Xing/Info é refeito (contagem, tamanho e índice de busca).
     */
    fun cut(src: File, p: Parsed, keep: List<LongRange>, out: File, cancelled: () -> Boolean, progress: (Float) -> Unit, id3: ByteArray = p.id3v2) {
        val kept = ArrayList<Frame>()
        var s = 0L
        for (f in p.frames) {
            if (keep.any { s in it }) kept.add(f)
            s += f.samples
        }
        if (kept.isEmpty()) throw java.io.IOException("nada sobrou depois do corte")
        RandomAccessFile(src, "r").use { raf ->
            out.outputStream().buffered(256 * 1024).use { o ->
                o.write(id3)
                p.tagFrame?.let { tf -> o.write(rebuildTagFrame(raf, tf, kept, keep.firstOrNull()?.first == 0L, p.frames.lastOrNull() in kept)) }
                val buf = ByteArray(2048)
                kept.forEachIndexed { i, f ->
                    if (i % 256 == 0) {
                        if (cancelled()) throw java.util.concurrent.CancellationException()
                        progress(i.toFloat() / kept.size)
                    }
                    raf.seek(f.pos)
                    raf.readFully(buf, 0, f.len)
                    o.write(buf, 0, f.len)
                }
                p.id3v1?.let { o.write(it) }
            }
        }
    }

    /** Refaz o quadro Xing/Info para o áudio cortado (e o CRC da tag LAME, se houver). */
    private fun rebuildTagFrame(raf: RandomAccessFile, tf: Frame, kept: List<Frame>, keptStart: Boolean, keptEnd: Boolean): ByteArray {
        val b = ByteArray(tf.len)
        raf.seek(tf.pos)
        raf.readFully(b)
        val off = xingOffset(b[1].toInt() and 0xFF, b[3].toInt() and 0xFF)
        val flags = int32(b, off + 4)
        var q = off + 8
        val audioBytes = kept.sumOf { it.len.toLong() }
        val total = audioBytes + tf.len
        if (flags and 1 != 0) { put32(b, q, kept.size); q += 4 }
        if (flags and 2 != 0) { put32(b, q, total.toInt()); q += 4 }
        if (flags and 4 != 0) {
            // Índice de busca: posição (em 1/256 do arquivo) de cada 1% do tempo.
            val cum = LongArray(kept.size + 1)
            for (i in kept.indices) cum[i + 1] = cum[i] + kept[i].len
            for (i in 0 until 100) {
                val idx = (i.toLong() * kept.size / 100).toInt()
                b[q + i] = ((tf.len + cum[idx]) * 256 / total).coerceIn(0, 255).toByte()
            }
            q += 100
        }
        if (flags and 8 != 0) q += 4
        // Tag LAME (36 bytes): atraso/enchimento, tamanho, CRC do áudio e CRC da própria tag.
        val lame = q
        if (lame + 36 <= b.size && String(b, lame, 4, Charsets.ISO_8859_1).let { it == "LAME" || it.startsWith("L") }) {
            if (!keptStart) {
                // Começo cortado: o atraso do codificador não existe mais no novo início.
                b[lame + 21] = 0
                b[lame + 22] = (b[lame + 22].toInt() and 0x0F).toByte()
            }
            if (!keptEnd) {
                // Fim cortado: o enchimento do original não vale mais.
                b[lame + 22] = (b[lame + 22].toInt() and 0xF0).toByte()
                b[lame + 23] = 0
            }
            put32(b, lame + 28, total.toInt())
            var crc = 0
            val buf = ByteArray(2048)
            for (f in kept) {
                raf.seek(f.pos)
                raf.readFully(buf, 0, f.len)
                crc = crc16(crc, buf, 0, f.len)
            }
            b[lame + 30] = (crc shr 8).toByte()
            b[lame + 31] = crc.toByte()
            val tagCrc = crc16(0, b, 0, lame + 34)
            b[lame + 34] = (tagCrc shr 8).toByte()
            b[lame + 35] = tagCrc.toByte()
        }
        return b
    }

    private fun int32(b: ByteArray, i: Int) =
        ((b[i].toInt() and 0xFF) shl 24) or ((b[i + 1].toInt() and 0xFF) shl 16) or ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)

    private fun put32(b: ByteArray, i: Int, v: Int) {
        b[i] = (v ushr 24).toByte()
        b[i + 1] = (v ushr 16).toByte()
        b[i + 2] = (v ushr 8).toByte()
        b[i + 3] = v.toByte()
    }

    /** CRC-16 da LAME (polinômio 0x8005 refletido). */
    private fun crc16(start: Int, b: ByteArray, off: Int, len: Int): Int {
        var crc = start
        for (i in off until off + len) {
            crc = crc xor (b[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1 }
        }
        return crc and 0xFFFF
    }

    // ---- Tags ----

    /** Campos editáveis (ID do quadro ID3v2.3). */
    val TAG_KEYS = listOf("TIT2", "TPE1", "TALB", "TPE2", "TRCK", "TYER", "TCON")

    /** Tags atuais do arquivo (só as que existem). */
    fun readTags(src: File): Map<String, String> {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(src.path)
            val keys = intArrayOf(
                MediaMetadataRetriever.METADATA_KEY_TITLE, MediaMetadataRetriever.METADATA_KEY_ARTIST,
                MediaMetadataRetriever.METADATA_KEY_ALBUM, MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST,
                MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER, MediaMetadataRetriever.METADATA_KEY_YEAR,
                MediaMetadataRetriever.METADATA_KEY_GENRE,
            )
            val m = LinkedHashMap<String, String>()
            TAG_KEYS.forEachIndexed { i, k -> r.extractMetadata(keys[i])?.trim()?.takeIf { it.isNotEmpty() }?.let { m[k] = it } }
            m
        } catch (e: Exception) {
            emptyMap()
        } finally {
            runCatching { r.release() }
        }
    }

    private fun textBody(s: String): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(1) // UTF-16 com BOM (vale na 2.3 e na 2.4)
        body.write(byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
        body.write(s.toByteArray(Charsets.UTF_16LE))
        body.write(byteArrayOf(0, 0))
        return body.toByteArray()
    }

    /**
     * ID3v2.3 com título, artista, álbum, artista do álbum, faixa, ano, gênero e capa do original.
     * [fields] (se dado) substitui os textos; valor vazio = sem o campo.
     */
    fun id3From(src: File, fields: Map<String, String>? = null): ByteArray {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(src.path)
            val frames = ByteArrayOutputStream()
            val values = fields ?: readTags(src)
            for (k in TAG_KEYS) values[k]?.trim()?.takeIf { it.isNotEmpty() }?.let { frame(frames, k, textBody(it), 3) }
            r.embeddedPicture?.let { pic ->
                val png = pic.size > 4 && pic[0] == 0x89.toByte() && pic[1] == 'P'.code.toByte()
                val body = ByteArrayOutputStream()
                body.write(0)
                body.write((if (png) "image/png" else "image/jpeg").toByteArray(Charsets.ISO_8859_1))
                body.write(0)
                body.write(3) // capa (frente)
                body.write(0) // descrição vazia
                body.write(pic)
                frame(frames, "APIC", body.toByteArray(), 3)
            }
            return tag(3, frames.toByteArray())
        } catch (e: Exception) {
            return ByteArray(0)
        } finally {
            runCatching { r.release() }
        }
    }

    /**
     * A tag ID3v2 [orig] (de um MP3) com os textos trocados por [fields]; os outros quadros
     * (capa, letra, comentários...) ficam. Tag que não dá para ler quadro a quadro: refeita do zero.
     */
    fun id3Merge(orig: ByteArray, fields: Map<String, String>, src: File): ByteArray {
        if (orig.size < 10 || orig[0] != 'I'.code.toByte()) return id3From(src, fields)
        val ver = orig[3].toInt()
        val flags = orig[5].toInt() and 0xFF
        // 2.2, dessincronização ou cabeçalho estendido: não vale o risco de estragar.
        if ((ver != 3 && ver != 4) || flags and 0xC0 != 0) return id3From(src, fields)
        val size = syncsafe(orig, 6)
        val end = (10 + size).coerceAtMost(orig.size)
        val kept = ByteArrayOutputStream()
        val yearIds = setOf("TYER", "TDRC", "TDAT", "TIME")
        var p = 10
        while (p + 10 <= end) {
            if (orig[p].toInt() == 0) break // enchimento
            val id = String(orig, p, 4, Charsets.ISO_8859_1)
            val len = if (ver == 4) syncsafe(orig, p + 4) else int32(orig, p + 4)
            if (len < 0 || p + 10 + len > end) break
            val replaced = id in TAG_KEYS || (id in yearIds && fields.containsKey("TYER"))
            if (!replaced) kept.write(orig, p, 10 + len)
            p += 10 + len
        }
        for (k in TAG_KEYS) {
            val v = fields[k]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            frame(kept, if (k == "TYER" && ver == 4) "TDRC" else k, textBody(v), ver)
        }
        val out = ByteArrayOutputStream()
        out.write(tag(ver, kept.toByteArray()))
        // Tags ID3v2 a mais, coladas depois da primeira: seguem como estavam.
        if (10 + size < orig.size) out.write(orig, 10 + size, orig.size - 10 - size)
        return out.toByteArray()
    }

    private fun syncsafe(b: ByteArray, i: Int) =
        ((b[i].toInt() and 0x7F) shl 21) or ((b[i + 1].toInt() and 0x7F) shl 14) or ((b[i + 2].toInt() and 0x7F) shl 7) or (b[i + 3].toInt() and 0x7F)

    private fun tag(ver: Int, frames: ByteArray): ByteArray {
        if (frames.isEmpty()) return ByteArray(0)
        val out = ByteArrayOutputStream()
        out.write("ID3".toByteArray(Charsets.ISO_8859_1))
        out.write(byteArrayOf(ver.toByte(), 0, 0))
        val n = frames.size
        out.write(byteArrayOf(((n shr 21) and 0x7F).toByte(), ((n shr 14) and 0x7F).toByte(), ((n shr 7) and 0x7F).toByte(), (n and 0x7F).toByte()))
        out.write(frames)
        return out.toByteArray()
    }

    private fun frame(out: OutputStream, id: String, body: ByteArray, ver: Int) {
        out.write(id.toByteArray(Charsets.ISO_8859_1))
        val n = body.size
        if (ver == 4) {
            out.write(byteArrayOf(((n shr 21) and 0x7F).toByte(), ((n shr 14) and 0x7F).toByte(), ((n shr 7) and 0x7F).toByte(), (n and 0x7F).toByte()))
        } else {
            out.write(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
        }
        out.write(byteArrayOf(0, 0))
        out.write(body)
    }
}
