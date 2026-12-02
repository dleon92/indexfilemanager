package app.index.files.ui.audio.edit

import de.sciss.jump3r.mp3.BitStream
import de.sciss.jump3r.mp3.GainAnalysis
import de.sciss.jump3r.mp3.GetAudio
import de.sciss.jump3r.mp3.ID3Tag
import de.sciss.jump3r.mp3.Lame
import de.sciss.jump3r.mp3.LameGlobalFlags
import de.sciss.jump3r.mp3.MPEGMode
import de.sciss.jump3r.mp3.Parse
import de.sciss.jump3r.mp3.Presets
import de.sciss.jump3r.mp3.Quantize
import de.sciss.jump3r.mp3.QuantizePVT
import de.sciss.jump3r.mp3.Reservoir
import de.sciss.jump3r.mp3.Takehiro
import de.sciss.jump3r.mp3.VBRTag
import de.sciss.jump3r.mp3.VbrMode
import de.sciss.jump3r.mp3.Version
import de.sciss.jump3r.mpg.Common
import de.sciss.jump3r.mpg.Interface
import de.sciss.jump3r.mpg.MPGLib
import java.io.OutputStream

/**
 * Codificador MP3 (jump3r, LAME em Java). A classe pronta da biblioteca (LameEncoder) usa
 * javax.sound, que o Android não tem; aqui os módulos são ligados como ela faz, sem isso.
 * CBR, sem tag Xing (o editor grava as tags ID3 à parte).
 */
class Mp3Encoder(inRate: Int, private val channels: Int, kbps: Int) {

    private val lame = Lame()
    private val gfp: LameGlobalFlags
    private var buf = ByteArray(0)

    init {
        val gaud = GetAudio()
        val ga = GainAnalysis()
        val bs = BitStream()
        val p = Presets()
        val qupvt = QuantizePVT()
        val qu = Quantize()
        val vbr = VBRTag()
        val ver = Version()
        val id3 = ID3Tag()
        val rv = Reservoir()
        val tak = Takehiro()
        val parse = Parse()
        val mpg = MPGLib()
        val intf = Interface()
        val common = Common()
        lame.setModules(ga, bs, p, qupvt, qu, vbr, ver, id3, mpg)
        bs.setModules(ga, mpg, ver, vbr)
        id3.setModules(bs, ver)
        p.setModules(lame)
        qu.setModules(bs, rv, qupvt, tak)
        qupvt.setModules(tak, rv, lame.enc.psy)
        rv.setModules(bs)
        tak.setModules(qupvt)
        vbr.setModules(lame, bs, ver)
        gaud.setModules(parse, mpg)
        parse.setModules(ver, id3, p)
        mpg.setModules(intf, common)
        intf.setModules(vbr, common)

        gfp = lame.lame_init()
        gfp.num_channels = channels
        gfp.in_samplerate = inRate
        gfp.out_samplerate = outRate(inRate)
        gfp.mode = if (channels == 1) MPEGMode.MONO else MPEGMode.JOINT_STEREO
        gfp.VBR = VbrMode.vbr_off
        gfp.brate = kbps
        gfp.quality = 5
        gfp.bWriteVbrTag = false
        id3.id3tag_init(gfp)
        gfp.write_id3tag_automatic = false
        gfp.findReplayGain = false
        if (lame.lame_init_params(gfp) < 0) throw java.io.IOException("codificador MP3 recusou os parâmetros")
    }

    /** [left]/[right]: amostras de 32 bits (16 bits << 16). Mono: [right] = [left]. */
    fun encode(left: IntArray, right: IntArray, frames: Int, out: OutputStream) {
        val need = (1.25 * frames + 7200).toInt()
        if (buf.size < need) buf = ByteArray(need)
        val n = lame.lame_encode_buffer_int(gfp, left, right, frames, buf, 0, buf.size)
        if (n < 0) throw java.io.IOException("falha ao codificar MP3 ($n)")
        if (n > 0) out.write(buf, 0, n)
    }

    fun finish(out: OutputStream) {
        if (buf.size < 7200) buf = ByteArray(7200)
        val n = lame.lame_encode_flush(gfp, buf, 0, buf.size)
        if (n > 0) out.write(buf, 0, n)
        lame.lame_close(gfp)
    }

    companion object {
        /** MP3 vai até 48 kHz: taxas maiores são reduzidas pela própria LAME. */
        fun outRate(r: Int): Int = when {
            r in intArrayOf(8000, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000) -> r
            r % 44100 == 0 -> 44100
            else -> 48000
        }
    }
}
