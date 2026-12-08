package app.index.files.data

import android.content.Context
import app.index.files.data.drive.DriveApi
import app.index.files.security.Vault
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Arquivos duplicados: mesmo conteúdo, não só o mesmo nome. Parte do índice (sem relistar):
 * 1. agrupa por tamanho (arquivos vazios ficam de fora);
 * 2. no aparelho, compara os primeiros 64 KB (descarta a maioria sem ler o arquivo todo);
 * 3. confirma com o MD5 do arquivo inteiro. No Drive o MD5 vem pronto da API, sem baixar nada,
 *    então um arquivo do celular e um do Drive também são comparados.
 * O mesmo arquivo visto por duas raízes (pasta dentro de outra, ou SAF e caminho) conta uma vez só:
 * apagar a "cópia" apagaria o único arquivo.
 */
class Duplicates(private val ctx: Context, private val vault: app.index.files.security.VaultEntry? = null) {

    class Entry(val root: Root, val item: FileItem) {
        /** Duração (ms) de vídeo/áudio no modo "parecidos"; -1 = não lida. */
        var durationMs: Long = -1
    }

    /**
     * Um conjunto de arquivos iguais ([reasons] = [SAME]; [size] de cada um) ou parecidos
     * ([reasons] = combinação de [NAME], [SIZE], [DURATION]; [size] = o maior).
     */
    class Group(val size: Long, val entries: MutableList<Entry>, val reasons: Int = SAME) {
        val identical get() = reasons == SAME
    }

    fun interface Progress {
        /** [stage]: 0 = lendo o índice, 1 = comparando o começo, 2 = comparando o conteúdo. */
        fun on(stage: Int, done: Int, total: Int)
    }

    val cancelled = AtomicBoolean(false)

    private fun check() {
        if (cancelled.get()) throw CancellationException()
    }

    private val sources = HashMap<Long, FileSource>()
    /** Dentro de uma pasta bloqueada: lê pelo [VaultSource] dela. */
    private fun src(r: Root) = sources.getOrPut(r.id) { Roots.source(ctx, r).let { b -> vault?.let { VaultSource(b, it) } ?: b } }

    /** Tudo do índice em [scope], sem repetir o mesmo arquivo físico. */
    private fun collect(scope: List<Pair<Root, String>>, progress: Progress): List<Entry> {
        val cache = ListingCache(ctx)
        progress.on(0, 0, scope.size)
        val seen = HashSet<String>()
        val all = ArrayList<Entry>()
        for ((i, pair) in scope.withIndex()) {
            check()
            val (r, folder) = pair
            // Pasta bloqueada: o índice cifrado dela (em memória enquanto aberta), não o comum.
            val files = vault?.let { VaultIndex.filesUnder(ctx, it, folder, skipHidden = true) } ?: cache.filesUnder(r.id, folder, skipHidden = true)
            for (it in files) {
                if (it.size <= 0) continue
                val key = if (r.isDrive) "d:" + it.id else Vault.localPathOf(r, it.id) ?: "${r.id}:${it.id}"
                if (seen.add(key)) all.add(Entry(r, it))
            }
            progress.on(0, i + 1, scope.size)
        }
        return all
    }

    /** [scope]: pares (raiz, pasta de partida); subpastas entram. */
    fun find(scope: List<Pair<Root, String>>, progress: Progress): List<Group> {
        val all = collect(scope, progress)
        val bySize = all.groupBy { it.item.size }.values.filter { it.size > 1 }

        // 2. Começo do arquivo (só no aparelho). Grupo com item do Drive vai direto para o MD5.
        val toHash = ArrayList<List<Entry>>()
        val heads = bySize.sumOf { g -> g.count { !it.root.isDrive } }
        var n = 0
        for (g in bySize) {
            check()
            val local = g.filter { !it.root.isDrive }
            val drive = g.filter { it.root.isDrive }
            val keep = ArrayList<Entry>(drive)
            if (local.size > 1 || drive.isNotEmpty()) {
                val byHead = HashMap<String, MutableList<Entry>>()
                for (e in local) {
                    check()
                    val h = runCatching { head(src(e.root), e.item) }.getOrNull()
                    progress.on(1, ++n, heads)
                    if (h != null) byHead.getOrPut(h) { ArrayList() }.add(e)
                }
                // Com Drive no grupo, o começo não decide (o Drive não tem como comparar o começo).
                for (list in byHead.values) if (list.size > 1 || drive.isNotEmpty()) keep.addAll(list)
            } else {
                n += local.size
            }
            if (keep.size > 1) toHash.add(keep)
        }

        // 3. Conteúdo inteiro (MD5).
        val total = toHash.sumOf { it.size }
        n = 0
        val out = ArrayList<Group>()
        for (g in toHash) {
            val byMd5 = LinkedHashMap<String, MutableList<Entry>>()
            for (e in g) {
                check()
                val md5 = runCatching {
                    if (e.root.isDrive) e.item.md5 ?: DriveApi.md5(ctx, e.item.id) else full(src(e.root), e.item)
                }.getOrNull()
                progress.on(2, ++n, total)
                if (md5 != null) byMd5.getOrPut(md5.lowercase()) { ArrayList() }.add(e)
            }
            for (list in byMd5.values) if (list.size > 1) out.add(Group(g.first().item.size, sortForKeep(list)))
        }
        // Os que mais liberam espaço primeiro.
        return out.sortedByDescending { it.size * (it.entries.size - 1) }
    }

    /** O primeiro fica (o mais antigo; empate: caminho mais curto); os outros vêm marcados para apagar. */
    private fun sortForKeep(list: List<Entry>) = list.sortedWith(
        compareBy<Entry>({ it.item.modified.takeIf { m -> m > 0 } ?: Long.MAX_VALUE }, { it.item.parentPath.length }, { it.item.name }),
    ).toMutableList()

    // ---- Parecidos ----

    /**
     * Arquivos parecidos: basta um critério (não precisam valer todos juntos).
     * - **Nome parecido**: o nome sem extensão, acentos, marcas de cópia ("(1)", "- Cópia", "copy", "_2"…) e
     *   pontuação é igual, ou difere em até 15% das letras (nomes com 5+ letras, mesmo tipo de arquivo).
     * - **Duração aproximada** (vídeo e áudio de 10 s ou mais): até 1 s de diferença, mesmo tipo.
     * - **Tamanho aproximado**: até 1% de diferença, mesmo tipo e extensão, a partir de 1 MB. Fotos têm tamanhos
     *   muito próximos por acaso; nelas o tamanho só conta junto com a data (até 1 dia) ou com o nome.
     * A comparação de tamanho e duração é contra o primeiro do grupo (não encadeia: 100 → 101 → 102…).
     */
    fun findSimilar(scope: List<Pair<Root, String>>, progress: Progress): List<Group> {
        val all = collect(scope, progress).filter { it.item.kind != FileItem.KIND_DIR }
        val n = all.size
        val parent = IntArray(n) { it }
        val why = IntArray(n)
        fun find(x: Int): Int {
            var a = x
            while (parent[a] != a) { parent[a] = parent[parent[a]]; a = parent[a] }
            return a
        }
        fun union(a: Int, b: Int, reason: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[rb] = ra
            why[a] = why[a] or reason
            why[b] = why[b] or reason
        }

        // Nome: chave limpa igual, depois parecida dentro de blocos (mesmo tipo e começo do nome).
        val keys = Array(n) { cleanName(all[it].item.name) }
        val byKey = HashMap<String, MutableList<Int>>()
        for (i in 0 until n) if (keys[i].length >= 3) byKey.getOrPut("${all[i].item.kind}|${keys[i]}") { ArrayList() }.add(i)
        for (list in byKey.values) for (j in 1 until list.size) union(list[0], list[j], NAME)
        val blocks = HashMap<String, MutableList<Int>>()
        for ((k, list) in byKey) {
            val key = keys[list[0]]
            if (key.length >= 5) blocks.getOrPut(k.substringBefore('|') + "|" + key.take(3)) { ArrayList() }.add(list[0])
        }
        for (b in blocks.values) {
            check()
            if (b.size < 2 || b.size > 400) continue
            for (x in 0 until b.size) for (y in x + 1 until b.size) {
                val a = keys[b[x]]
                val c = keys[b[y]]
                val max = maxOf(a.length, c.length)
                if (kotlin.math.abs(a.length - c.length) > max * 0.15) continue
                // Só números diferentes (IMG_20240101_120000 e _120001): sequência da câmera, não cópia.
                if (a.filter { !it.isDigit() } == c.filter { !it.isDigit() }) continue
                if (a.count { it.isLetter() } < 4) continue
                if (levenshtein(a, c, (max * 0.15).toInt()) <= max * 0.15) union(b[x], b[y], NAME)
            }
        }

        // Tamanho aproximado.
        val oneDay = 24L * 3600 * 1000
        for ((_, list) in (0 until n).filter { all[it].item.size >= 1_000_000 }.groupBy { all[it].item.kind.toString() + "|" + all[it].item.ext }) {
            val sorted = list.sortedBy { all[it].item.size }
            var a = 0
            while (a < sorted.size) {
                check()
                val anchor = all[sorted[a]].item
                var b = a + 1
                while (b < sorted.size && all[sorted[b]].item.size <= anchor.size * 1.01) {
                    val other = all[sorted[b]].item
                    val photo = anchor.kind == FileItem.KIND_IMAGE
                    val ok = !photo || kotlin.math.abs(anchor.modified - other.modified) <= oneDay || keys[sorted[a]] == keys[sorted[b]]
                    if (ok) union(sorted[a], sorted[b], SIZE)
                    b++
                }
                a = b
            }
        }

        // Duração aproximada (vídeo e áudio).
        val media = (0 until n).filter { all[it].item.kind == FileItem.KIND_VIDEO || all[it].item.kind == FileItem.KIND_AUDIO }
        var driveCalls = 0
        for ((k, i) in media.withIndex()) {
            check()
            val e = all[i]
            e.durationMs = runCatching {
                if (e.root.isDrive) {
                    if (e.item.kind == FileItem.KIND_VIDEO && driveCalls++ < MAX_DRIVE_DURATIONS) DriveApi.videoDurationMs(ctx, e.item.id) ?: -1 else -1
                } else {
                    duration(src(e.root), e.item)
                }
            }.getOrDefault(-1L)
            progress.on(3, k + 1, media.size)
        }
        for ((_, list) in media.filter { all[it].durationMs >= 10_000 }.groupBy { all[it].item.kind }) {
            val sorted = list.sortedBy { all[it].durationMs }
            var a = 0
            while (a < sorted.size) {
                val anchor = all[sorted[a]].durationMs
                var b = a + 1
                while (b < sorted.size && all[sorted[b]].durationMs - anchor <= 1000) {
                    union(sorted[a], sorted[b], DURATION)
                    b++
                }
                a = b
            }
        }

        val groups = HashMap<Int, MutableList<Int>>()
        for (i in 0 until n) if (why[i] != 0) groups.getOrPut(find(i)) { ArrayList() }.add(i)
        return groups.values.filter { it.size > 1 }.map { idx ->
            val reasons = idx.fold(0) { acc, i -> acc or why[i] }
            Group(idx.maxOf { all[it].item.size }, sortForKeep(idx.map { all[it] }), reasons)
        }.sortedByDescending { it.entries.size }
    }

    private fun duration(src: FileSource, item: FileItem): Long {
        val fd = src.openFd(item) ?: return -1
        return fd.use {
            val mmr = android.media.MediaMetadataRetriever()
            try {
                mmr.setDataSource(it.fileDescriptor)
                mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: -1
            } finally {
                mmr.release()
            }
        }
    }

    private fun head(src: FileSource, item: FileItem): String = src.openRead(item).use { inp ->
        val md = MessageDigest.getInstance("MD5")
        val buf = ByteArray(HEAD)
        var read = 0
        while (read < HEAD) {
            val k = inp.read(buf, read, HEAD - read)
            if (k < 0) break
            read += k
        }
        md.update(buf, 0, read)
        hex(md.digest())
    }

    private fun full(src: FileSource, item: FileItem): String = src.openRead(item).use { inp ->
        val md = MessageDigest.getInstance("MD5")
        val buf = ByteArray(256 * 1024)
        while (true) {
            check()
            val k = inp.read(buf)
            if (k < 0) break
            md.update(buf, 0, k)
        }
        hex(md.digest())
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    companion object {
        private const val HEAD = 64 * 1024
        private const val MAX_DRIVE_DURATIONS = 300

        const val SAME = 8
        const val NAME = 1
        const val SIZE = 2
        const val DURATION = 4

        private val COPY_MARKS = Regex(
            "(\\s*[-_ ]\\s*(copia|copy|copie|kopie)(\\s*\\(?\\d+\\)?)?)|(\\s*\\(\\d+\\))|(\\s+\\d{1,2})$|(_\\d{1,2})$",
        )

        /** Nome comparável: sem extensão, acentos, marcas de cópia e pontuação. */
        fun cleanName(name: String): String {
            var s = normalizeName(name.substringBeforeLast('.', name))
            repeat(2) { s = s.replace(COPY_MARKS, "") }
            return s.replace(Regex("[^\\p{L}\\p{N}]+"), "")
        }

        /** Distância de edição, parando cedo acima de [limit]. */
        fun levenshtein(a: String, b: String, limit: Int): Int {
            var prev = IntArray(b.length + 1) { it }
            var cur = IntArray(b.length + 1)
            for (i in 1..a.length) {
                cur[0] = i
                var rowMin = cur[0]
                for (j in 1..b.length) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                    if (cur[j] < rowMin) rowMin = cur[j]
                }
                if (rowMin > limit) return limit + 1
                val t = prev; prev = cur; cur = t
            }
            return prev[b.length]
        }
    }
}
