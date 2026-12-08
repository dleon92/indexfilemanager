package app.index.files.ui.video.edit

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Região com efeito no próprio vídeo (posições de 0 a 1 no quadro final, como os textos):
 * lupa (elipse ampliada com borda branca), desfoque ou pixelado (retângulo).
 */
data class Lens(
    val x: Float, val y: Float, val w: Float, val h: Float, val rot: Float,
    /** Lupa: aumento; desfoque e pixelado: força de 0 a 1. */
    val amount: Float,
    val kind: Int = Overlay.LENS,
) {
    /** Lado do bloco do pixelado, em pixels do quadro. */
    fun block(fw: Int, fh: Int) = max(3f, min(w * fw, h * fh) * (0.03f + amount.coerceIn(0f, 1f) * 0.2f))

    /** Raio do desfoque, em pixels do quadro. */
    fun blurRadius(fw: Int, fh: Int) = max(3f, min(w * fw, h * fh) * (0.02f + amount.coerceIn(0f, 1f) * 0.18f))

    companion object {
        const val MAX = 6
        const val DEFAULT_ZOOM = 2f
        const val DEFAULT_STRENGTH = 0.5f
        /** Fração do raio ocupada pela borda da lupa. */
        const val RING = 0.04f

        fun of(o: Overlay, t: Long): Lens {
            val g = o.geoAt(t)
            val a = if (o.kind == Overlay.LENS) o.amount.coerceIn(1.1f, 6f) else o.amount.coerceIn(0f, 1f)
            return Lens(g.x, g.y, g.w, g.h, g.rot, a, o.kind)
        }

        /** Efeitos de [list] ativos em [t] (ms do vídeo final). */
        fun at(list: List<Overlay>, t: Long) = list.filter { Overlay.tracked(it.kind) && it.activeAt(t) }.map { of(it, t) }

        /** Os mesmos efeitos num bitmap (quadro, GIF e imagens na prévia): no próprio bitmap. */
        fun applyCpu(b: Bitmap, lenses: List<Lens>) {
            if (lenses.isEmpty()) return
            val w = b.width
            val h = b.height
            for (l in lenses.take(MAX)) {
                val src = IntArray(w * h)
                b.getPixels(src, 0, w, 0, 0, w, h)
                val dst = src.copyOf()
                val cx = l.x * w
                val cy = l.y * h
                val rx = max(1f, l.w * w / 2)
                val ry = max(1f, l.h * h / 2)
                val a = Math.toRadians(l.rot.toDouble())
                val c = cos(a).toFloat()
                val s = sin(a).toFloat()
                val reach = kotlin.math.hypot(rx, ry)
                val x0 = max(0, (cx - reach).toInt())
                val x1 = min(w - 1, (cx + reach).toInt() + 1)
                val y0 = max(0, (cy - reach).toInt())
                val y1 = min(h - 1, (cy + reach).toInt() + 1)
                if (x1 < x0 || y1 < y0) continue
                // Desfoque: a área reduzida e ampliada de novo (em etapas, para suavizar).
                val soft = if (l.kind == Overlay.BLUR) blurred(b, x0, y0, x1 - x0 + 1, y1 - y0 + 1, l.blurRadius(w, h)) else null
                val block = l.block(w, h)
                for (y in y0..y1) for (x in x0..x1) {
                    val dx = x - cx
                    val dy = y - cy
                    // No sistema da região (desfazendo o giro).
                    val lx = (dx * c + dy * s) / rx
                    val ly = (-dx * s + dy * c) / ry
                    when (l.kind) {
                        Overlay.LENS -> {
                            val r = lx * lx + ly * ly
                            if (r > 1f) continue
                            if (r > (1 - RING) * (1 - RING)) {
                                dst[y * w + x] = 0xFFFFFFFF.toInt()
                                continue
                            }
                            val sx = (cx + dx / l.amount).roundToInt().coerceIn(0, w - 1)
                            val sy = (cy + dy / l.amount).roundToInt().coerceIn(0, h - 1)
                            dst[y * w + x] = src[sy * w + sx]
                        }
                        Overlay.PIXEL -> {
                            if (abs(lx) > 1f || abs(ly) > 1f) continue
                            val sx = ((Math.floor((x / block).toDouble()) + 0.5) * block).toInt().coerceIn(0, w - 1)
                            val sy = ((Math.floor((y / block).toDouble()) + 0.5) * block).toInt().coerceIn(0, h - 1)
                            dst[y * w + x] = src[sy * w + sx]
                        }
                        Overlay.BLUR -> {
                            if (abs(lx) > 1f || abs(ly) > 1f || soft == null) continue
                            dst[y * w + x] = soft[(y - y0) * (x1 - x0 + 1) + (x - x0)]
                        }
                    }
                }
                b.setPixels(dst, 0, w, 0, 0, w, h)
            }
        }

        private fun blurred(b: Bitmap, x: Int, y: Int, bw: Int, bh: Int, radius: Float): IntArray {
            val f = max(2f, radius / 2)
            val sub = Bitmap.createBitmap(b, x, y, bw, bh)
            val mid = Bitmap.createScaledBitmap(sub, max(1, (bw / f * 2).toInt()), max(1, (bh / f * 2).toInt()), true)
            val small = Bitmap.createScaledBitmap(mid, max(1, (bw / f).toInt()), max(1, (bh / f).toInt()), true)
            val up = Bitmap.createScaledBitmap(small, mid.width, mid.height, true)
            val big = Bitmap.createScaledBitmap(up, bw, bh, true)
            val out = IntArray(bw * bh)
            big.getPixels(out, 0, bw, 0, 0, bw, bh)
            for (t in listOf(sub, mid, small, up, big).distinct()) if (t !== b) t.recycle()
            return out
        }
    }
}

/**
 * Efeito de vídeo com as regiões. Na prévia [lenses] muda entre quadros; na exportação [timed]
 * recebe o tempo desde o primeiro quadro da parte (µs) e diz as regiões daquele quadro.
 */
@UnstableApi
class LensEffect(lenses: List<Lens> = emptyList(), private val timed: ((Long) -> List<Lens>)? = null) : GlEffect {
    @Volatile var lenses: List<Lens> = lenses

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = Program(this, useHdr)

    override fun isNoOp(inputWidth: Int, inputHeight: Int) = false

    private class Program(private val fx: LensEffect, useHdr: Boolean) : BaseGlShaderProgram(useHdr, 1) {
        private val program = try {
            GlProgram(VERTEX, FRAGMENT).apply {
                setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
            }
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
        private var w = 1
        private var h = 1
        private var firstUs = Long.MIN_VALUE

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            w = inputWidth
            h = inputHeight
            return Size(inputWidth, inputHeight)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                val list = fx.timed?.let { f ->
                    if (firstUs == Long.MIN_VALUE) firstUs = presentationTimeUs
                    f(presentationTimeUs - firstUs)
                } ?: fx.lenses
                program.use()
                program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                // Uniforms soltos (sem vetores): o GlProgram registra vetores como "nome[0]".
                for (i in 0 until Lens.MAX) {
                    val l = list.getOrNull(i)
                    if (l == null) {
                        program.setFloatsUniform("uGeo$i", floatArrayOf(-10f, -10f, 1f, 1f))
                        program.setFloatsUniform("uRz$i", floatArrayOf(1f, 0f, 1f, 0f))
                        continue
                    }
                    // Coordenadas de textura (y para cima); raios em pixels.
                    program.setFloatsUniform("uGeo$i", floatArrayOf(l.x, 1f - l.y, max(1f, l.w * w / 2), max(1f, l.h * h / 2)))
                    val a = Math.toRadians(l.rot.toDouble())
                    val p = when (l.kind) {
                        Overlay.BLUR -> l.blurRadius(w, h)
                        Overlay.PIXEL -> l.block(w, h)
                        else -> l.amount
                    }
                    val kind = when (l.kind) {
                        Overlay.BLUR -> 2f
                        Overlay.PIXEL -> 3f
                        else -> 1f
                    }
                    program.setFloatsUniform("uRz$i", floatArrayOf(cos(a).toFloat(), sin(a).toFloat(), p, kind))
                }
                program.setFloatsUniform("uSize", floatArrayOf(w.toFloat(), h.toFloat()))
                program.setFloatUniform("uRing", Lens.RING)
                program.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e, presentationTimeUs)
            }
        }

        override fun release() {
            super.release()
            try {
                program.delete()
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e)
            }
        }
    }

    private companion object {
        const val VERTEX = """
attribute vec4 aFramePosition;
varying vec2 vTexSamplingCoord;
void main() {
  gl_Position = aFramePosition;
  vTexSamplingCoord = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""
        // rz: cos, sin, parâmetro (aumento, raio do desfoque ou bloco em px), tipo (0 nada,
        // 1 lupa, 2 desfoque, 3 pixelado).
        const val FRAGMENT = """
precision highp float;
uniform sampler2D uTexSampler;
uniform vec4 uGeo0;
uniform vec4 uGeo1;
uniform vec4 uGeo2;
uniform vec4 uGeo3;
uniform vec4 uGeo4;
uniform vec4 uGeo5;
uniform vec4 uRz0;
uniform vec4 uRz1;
uniform vec4 uRz2;
uniform vec4 uRz3;
uniform vec4 uRz4;
uniform vec4 uRz5;
uniform vec2 uSize;
uniform float uRing;
varying vec2 vTexSamplingCoord;
vec4 region(vec4 col, vec2 uv, vec4 g, vec4 rz) {
  if (rz.w < 0.5) return col;
  vec2 d = (uv - g.xy) * uSize;
  vec2 l = vec2(d.x * rz.x - d.y * rz.y, d.x * rz.y + d.y * rz.x) / g.zw;
  if (rz.w < 1.5) {
    float r = dot(l, l);
    if (r > 1.0) return col;
    float inner = (1.0 - uRing) * (1.0 - uRing);
    if (r > inner) return vec4(1.0, 1.0, 1.0, col.a);
    return texture2D(uTexSampler, g.xy + d / rz.z / uSize);
  }
  if (abs(l.x) > 1.0 || abs(l.y) > 1.0) return col;
  vec2 p = uv * uSize;
  if (rz.w < 2.5) {
    vec4 s = vec4(0.0);
    for (int k = 0; k < 48; k++) {
      float fk = float(k);
      float rr = sqrt((fk + 0.5) / 48.0) * rz.z;
      float a = fk * 2.39996;
      s += texture2D(uTexSampler, (p + vec2(cos(a), sin(a)) * rr) / uSize);
    }
    return s / 48.0;
  }
  vec2 c = (floor(p / rz.z) + 0.5) * rz.z;
  return texture2D(uTexSampler, c / uSize);
}
void main() {
  vec2 uv = vTexSamplingCoord;
  vec4 col = texture2D(uTexSampler, uv);
  col = region(col, uv, uGeo0, uRz0);
  col = region(col, uv, uGeo1, uRz1);
  col = region(col, uv, uGeo2, uRz2);
  col = region(col, uv, uGeo3, uRz3);
  col = region(col, uv, uGeo4, uRz4);
  col = region(col, uv, uGeo5, uRz5);
  gl_FragColor = col;
}
"""
    }
}
