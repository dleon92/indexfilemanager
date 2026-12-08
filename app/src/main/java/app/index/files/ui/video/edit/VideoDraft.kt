package app.index.files.ui.video.edit

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Rascunhos do editor de vídeo: o projeto (clipes, trechos, efeitos, objetos, música) gravado a
 * cada mudança, para continuar depois de sair do editor ou de o Android fechá-lo. Cada sessão do
 * editor tem uma pasta própria em files/videodrafts/<id>; nela ficam também as cópias que o editor
 * precisa (vídeos do Drive, imagens inseridas), que antes iam para o cache e sumiam ao fechar.
 * O projeto só existe (project.json) quando há alguma edição.
 */
object VideoDraft {

    private const val VERSION = 1
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "video-draft").apply { isDaemon = true } }

    class Info(val id: String, val name: String, val savedAt: Long, val clips: Int, val outMs: Long, val key: String)

    fun root(ctx: Context) = File(ctx.filesDir, "videodrafts").apply { mkdirs() }
    fun dir(ctx: Context, id: String) = File(root(ctx), id)
    fun media(ctx: Context, id: String) = File(dir(ctx, id), "media").apply { mkdirs() }
    private fun project(ctx: Context, id: String) = File(dir(ctx, id), "project.json")

    fun newId() = System.currentTimeMillis().toString(36) + "_" + (Math.random() * 1e6).toLong().toString(36)

    fun exists(ctx: Context, id: String) = project(ctx, id).isFile

    /** Grava em segundo plano (troca atômica: nunca fica um arquivo pela metade). */
    fun save(ctx: Context, id: String, json: JSONObject) {
        val app = ctx.applicationContext
        val text = json.toString()
        writer.execute {
            runCatching {
                val f = project(app, id)
                f.parentFile?.mkdirs()
                val tmp = File(f.path + ".tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(f)) {
                    f.delete()
                    tmp.renameTo(f)
                }
            }
        }
    }

    /** Sem edição: tira o projeto (a pasta continua, com as cópias em uso). */
    fun clearProject(ctx: Context, id: String) {
        val app = ctx.applicationContext
        writer.execute { project(app, id).delete() }
    }

    fun read(ctx: Context, id: String): JSONObject? = runCatching { JSONObject(project(ctx, id).readText()) }.getOrNull()

    /** Apaga o rascunho e as cópias dele (menos [keep], ainda em uso por uma exportação). */
    fun delete(ctx: Context, id: String, keep: Collection<File> = emptyList()) {
        val app = ctx.applicationContext
        writer.execute {
            val d = dir(app, id)
            val k = keep.map { it.absolutePath }.toSet()
            d.walkBottomUp().forEach { f -> if (f.absolutePath !in k) f.delete() }
        }
    }

    fun list(ctx: Context): List<Info> = (root(ctx).listFiles() ?: emptyArray())
        .filter { File(it, "project.json").isFile }
        .mapNotNull { d ->
            val j = read(ctx, d.name) ?: return@mapNotNull null
            val clips = j.optJSONArray("clips") ?: JSONArray()
            Info(d.name, j.optString("name"), j.optLong("savedAt"), clips.length(), j.optLong("outMs"), j.optString("key"))
        }
        .sortedByDescending { it.savedAt }

    fun findByKey(ctx: Context, key: String): Info? = list(ctx).firstOrNull { it.key == key }

    /** Pastas sem projeto e sem sessão aberta (sobras): apaga, menos [current]. */
    fun cleanOrphans(ctx: Context, current: String?) {
        if (VideoExport.busy) return
        val app = ctx.applicationContext
        writer.execute {
            (root(app).listFiles() ?: emptyArray()).forEach { d ->
                if (d.name != current && !File(d, "project.json").isFile) d.deleteRecursively()
            }
        }
    }

    // ---- Modelo <-> JSON ----

    fun colorJson(c: ColorFx) = JSONObject().apply {
        put("br", c.brightness); put("co", c.contrast); put("sa", c.saturation); put("wa", c.warmth)
        put("bl", c.blacks); put("wh", c.whites); put("sh", c.shadows)
        put("r", c.red); put("g", c.green); put("b", c.blue); put("preset", c.preset); put("inv", c.invert)
    }

    fun color(j: JSONObject?) = if (j == null) ColorFx() else ColorFx(
        j.optInt("br"), j.optInt("co"), j.optInt("sa"), j.optInt("wa"), j.optInt("bl"), j.optInt("wh"), j.optInt("sh"),
        j.optInt("r"), j.optInt("g"), j.optInt("b"), j.optInt("preset"), j.optBoolean("inv"),
    )

    fun segJson(s: Seg) = JSONObject().apply {
        put("id", s.id); put("from", s.from); put("to", s.to); put("removed", s.removed)
        val f = s.fx
        put("color", colorJson(f.color)); put("rot", f.rotation); put("fh", f.flipH); put("fv", f.flipV)
        put("speed", f.speed100); put("mute", f.mute); put("vol", f.volume)
    }

    /** Trecho com id novo (os ids são da sessão); [ids] guarda a troca para os objetos. */
    fun seg(j: JSONObject, ids: MutableMap<Int, Int>): Seg {
        val n = Seg.newId()
        ids[j.optInt("id")] = n
        return Seg(
            n, j.optLong("from"), j.optLong("to"),
            SegFx(
                color(j.optJSONObject("color")), j.optInt("rot"), j.optBoolean("fh"), j.optBoolean("fv"),
                j.optInt("speed", 100), j.optBoolean("mute"), j.optInt("vol", 100),
            ),
            j.optBoolean("removed"),
        )
    }

    fun fxJson(f: VideoFx) = JSONObject().apply {
        put("rot", f.rotation)
        f.crop?.let { c -> put("crop", JSONArray().apply { c.forEach { put(it.toDouble()) } }) }
        put("cropAspect", f.cropAspect)
        f.musicUri?.let { put("music", it.toString()) }
        f.musicName?.let { put("musicName", it) }
        put("musicVol", f.musicVolume)
    }

    fun fx(j: JSONObject?): VideoFx {
        if (j == null) return VideoFx()
        val crop = j.optJSONArray("crop")?.let { a -> FloatArray(a.length()) { a.optDouble(it).toFloat() } }
        return VideoFx(
            j.optInt("rot"), crop, j.optInt("cropAspect"),
            j.optString("music").takeIf { it.isNotEmpty() }?.let { Uri.parse(it) },
            j.optString("musicName").takeIf { it.isNotEmpty() }, j.optInt("musicVol", 60),
        )
    }

    fun overlayJson(o: Overlay) = JSONObject().apply {
        put("kind", o.kind); put("text", o.text); put("color", o.color); put("size", o.size.toDouble())
        put("x", o.x.toDouble()); put("y", o.y.toDouble()); put("w", o.w.toDouble()); put("h", o.h.toDouble())
        put("filled", o.filled)
        o.segs?.let { s -> put("segs", JSONArray().apply { s.forEach { put(it) } }) }
        o.image?.let { put("image", it) }
        put("start", o.startMs); put("dur", o.durMs); put("rot", o.rot.toDouble()); put("sx", o.sx.toDouble())
        put("amount", o.amount.toDouble())
        if (o.keys.isNotEmpty()) put("keys", JSONArray().apply {
            o.keys.forEach { k ->
                put(JSONArray().apply {
                    put(k.t); put(k.x.toDouble()); put(k.y.toDouble()); put(k.w.toDouble()); put(k.h.toDouble()); put(k.rot.toDouble())
                })
            }
        })
    }

    fun overlay(j: JSONObject, ids: Map<Int, Int>): Overlay {
        fun f(k: String, d: Float) = j.optDouble(k, d.toDouble()).toFloat()
        val segs = j.optJSONArray("segs")?.let { a -> (0 until a.length()).mapNotNull { ids[a.optInt(it)] }.toSet() }
        val keys = ArrayList<Overlay.Key>()
        j.optJSONArray("keys")?.let { a ->
            for (i in 0 until a.length()) {
                val k = a.optJSONArray(i) ?: continue
                keys.add(Overlay.Key(k.optLong(0), k.optDouble(1).toFloat(), k.optDouble(2).toFloat(), k.optDouble(3).toFloat(), k.optDouble(4).toFloat(), k.optDouble(5).toFloat()))
            }
        }
        return Overlay(
            j.optInt("kind"), j.optString("text"), j.optInt("color", 0xFFFFFFFF.toInt()), f("size", 0.08f),
            f("x", 0.5f), f("y", 0.5f), f("w", 0.3f), f("h", 0.2f), j.optBoolean("filled"), segs,
            j.optString("image").takeIf { it.isNotEmpty() }, j.optLong("start"), j.optLong("dur"),
            f("rot", 0f), f("sx", 1f), f("amount", 0f), keys,
        )
    }
}
