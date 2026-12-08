package app.index.files.ui.video.edit

import android.graphics.Bitmap
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream

/**
 * GIF animado (GIF89a) com uma paleta de 256 cores para o trecho todo (corte mediano sobre
 * amostras dos quadros) e compressão LZW. Leve e sem bibliotecas.
 */
class GifEncoder(private val file: File, private val w: Int, private val h: Int, private val delayMs: Int) {

    private val frames = ArrayList<ByteArray>()
    /** Histograma 5-5-5 bits de todos os quadros (para a paleta). */
    private val hist = IntArray(32768)

    /** Guarda um quadro (já no tamanho [w]×[h]) como RGB 5-5-5. */
    fun add(b: Bitmap) {
        val px = IntArray(w * h)
        val s = if (b.width == w && b.height == h) b else Bitmap.createScaledBitmap(b, w, h, true)
        s.getPixels(px, 0, w, 0, 0, w, h)
        if (s !== b) s.recycle()
        val q = ByteArray(w * h * 2)
        for (i in px.indices) {
            val c = px[i]
            val k = ((c shr 19) and 0x1F shl 10) or ((c shr 11) and 0x1F shl 5) or ((c shr 3) and 0x1F)
            hist[k]++
            q[i * 2] = (k shr 8).toByte()
            q[i * 2 + 1] = k.toByte()
        }
        frames.add(q)
    }

    val count get() = frames.size

    fun finish(cancelled: () -> Boolean, progress: (Float) -> Unit) {
        val (palette, map) = palette()
        BufferedOutputStream(file.outputStream(), 1 shl 16).use { o ->
            o.write("GIF89a".toByteArray())
            le16(o, w); le16(o, h)
            o.write(0xF7) // tabela global de 256 cores
            o.write(0); o.write(0)
            for (i in 0 until 256) {
                val c = palette.getOrElse(i) { 0 }
                o.write((c shr 16) and 0xFF); o.write((c shr 8) and 0xFF); o.write(c and 0xFF)
            }
            // Repetir sempre (NETSCAPE2.0).
            o.write(byteArrayOf(0x21, 0xFF.toByte(), 11) + "NETSCAPE2.0".toByteArray() + byteArrayOf(3, 1, 0, 0, 0))
            val idx = ByteArray(w * h)
            frames.forEachIndexed { fi, q ->
                if (cancelled()) throw java.util.concurrent.CancellationException()
                for (i in idx.indices) {
                    val k = ((q[i * 2].toInt() and 0xFF) shl 8) or (q[i * 2 + 1].toInt() and 0xFF)
                    idx[i] = map[k]
                }
                // Controle gráfico: tempo do quadro em centésimos.
                o.write(byteArrayOf(0x21, 0xF9.toByte(), 4, 0))
                le16(o, (delayMs / 10).coerceAtLeast(2))
                o.write(0); o.write(0)
                o.write(0x2C)
                le16(o, 0); le16(o, 0); le16(o, w); le16(o, h)
                o.write(0)
                lzw(o, idx)
                progress((fi + 1f) / frames.size)
            }
            o.write(0x3B)
        }
    }

    /** Corte mediano em 256 caixas; devolve a paleta e o mapa 5-5-5 → índice. */
    private fun palette(): Pair<IntArray, ByteArray> {
        class Box(val keys: IntArray)
        val used = (0 until 32768).filter { hist[it] > 0 }.toIntArray()
        val boxes = arrayListOf(Box(used))
        while (boxes.size < 256) {
            // Divide a caixa com mais pixels que ainda tem mais de uma cor.
            val b = boxes.filter { it.keys.size > 1 }.maxByOrNull { bx -> bx.keys.sumOf { hist[it].toLong() } } ?: break
            fun ch(k: Int, c: Int) = (k shr (10 - 5 * c)) and 0x1F
            val ranges = (0..2).map { c -> b.keys.maxOf { ch(it, c) } - b.keys.minOf { ch(it, c) } }
            val c = ranges.indices.maxByOrNull { ranges[it] }!!
            val sorted = b.keys.sortedBy { ch(it, c) }
            val total = sorted.sumOf { hist[it].toLong() }
            var acc = 0L
            var cut = 1
            for (i in sorted.indices) {
                acc += hist[sorted[i]]
                if (acc >= total / 2) {
                    cut = (i + 1).coerceIn(1, sorted.size - 1)
                    break
                }
            }
            boxes.remove(b)
            boxes.add(Box(sorted.subList(0, cut).toIntArray()))
            boxes.add(Box(sorted.subList(cut, sorted.size).toIntArray()))
        }
        val pal = IntArray(256)
        val map = ByteArray(32768)
        boxes.forEachIndexed { i, b ->
            var r = 0L; var g = 0L; var bl = 0L; var n = 0L
            for (k in b.keys) {
                val c = hist[k].toLong()
                r += ((k shr 10) and 0x1F) * c; g += ((k shr 5) and 0x1F) * c; bl += (k and 0x1F) * c; n += c
            }
            if (n == 0L) n = 1
            pal[i] = (((r * 255 / 31 / n).toInt()) shl 16) or (((g * 255 / 31 / n).toInt()) shl 8) or (bl * 255 / 31 / n).toInt()
            for (k in b.keys) map[k] = i.toByte()
        }
        return pal to map
    }

    private fun le16(o: OutputStream, v: Int) {
        o.write(v and 0xFF)
        o.write((v shr 8) and 0xFF)
    }

    /** LZW de 8 bits (códigos de até 12 bits), em blocos de 255 bytes. */
    private fun lzw(o: OutputStream, data: ByteArray) {
        val minCode = 8
        o.write(minCode)
        val clear = 1 shl minCode
        val eoi = clear + 1
        val block = ByteArray(255)
        var blockLen = 0
        var bitBuf = 0
        var bitCount = 0
        var codeSize = minCode + 1
        fun flushBlock() {
            if (blockLen > 0) {
                o.write(blockLen)
                o.write(block, 0, blockLen)
                blockLen = 0
            }
        }
        fun emit(code: Int) {
            bitBuf = bitBuf or (code shl bitCount)
            bitCount += codeSize
            while (bitCount >= 8) {
                block[blockLen++] = (bitBuf and 0xFF).toByte()
                if (blockLen == 255) flushBlock()
                bitBuf = bitBuf ushr 8
                bitCount -= 8
            }
        }
        // Dicionário: (prefixo << 8 | byte) → código.
        val dict = HashMap<Int, Int>(8192)
        var next = eoi + 1
        emit(clear)
        var prefix = data[0].toInt() and 0xFF
        for (i in 1 until data.size) {
            val k = data[i].toInt() and 0xFF
            val key = (prefix shl 8) or k
            val found = dict[key]
            if (found != null) {
                prefix = found
                continue
            }
            emit(prefix)
            if (next < 4096) {
                dict[key] = next++
                if (next > (1 shl codeSize) && codeSize < 12) codeSize++
            } else {
                emit(clear)
                dict.clear()
                next = eoi + 1
                codeSize = minCode + 1
            }
            prefix = k
        }
        emit(prefix)
        emit(eoi)
        if (bitCount > 0) {
            block[blockLen++] = (bitBuf and 0xFF).toByte()
            if (blockLen == 255) flushBlock()
        }
        flushBlock()
        o.write(0)
    }
}
