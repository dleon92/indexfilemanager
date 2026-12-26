package app.index.files.ui.video

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

/**
 * Cache dos vídeos tocados por streaming (Drive): o que já tocou fica no aparelho, então voltar,
 * pular para trás ou assistir de novo não baixa outra vez. Pasta privada do app, apagada pelo
 * Android se faltar espaço; os mais antigos saem primeiro quando passa do limite.
 */
@OptIn(UnstableApi::class)
object VideoCache {
    private const val MAX_BYTES = 2L * 1024 * 1024 * 1024 // 2 GB
    @Volatile private var cache: SimpleCache? = null

    @Synchronized
    private fun cache(ctx: Context): SimpleCache = cache ?: SimpleCache(
        File(ctx.applicationContext.cacheDir, "video_stream"),
        LeastRecentlyUsedCacheEvictor(MAX_BYTES),
        StandaloneDatabaseProvider(ctx.applicationContext),
    ).also { cache = it }

    /** Fonte de dados que lê do cache e só busca na rede o que faltar. */
    fun factory(ctx: Context): CacheDataSource.Factory = CacheDataSource.Factory()
        .setCache(cache(ctx))
        .setUpstreamDataSourceFactory(DefaultDataSource.Factory(ctx.applicationContext))
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    /** Chave estável do vídeo (o endereço do streaming muda a cada vez): id, tamanho e data. */
    fun key(id: String, size: Long, modified: Long) = "drive:$id:$size:$modified"

    fun sizeBytes(): Long = cache?.cacheSpace ?: 0L

    /** Esvazia (Configurações). */
    @Synchronized
    fun clear(ctx: Context) {
        val c = cache(ctx)
        c.keys.toList().forEach { c.removeResource(it) }
    }
}

/** Só os vídeos com chave do Drive passam pelo cache; arquivos do aparelho são lidos direto. */
@OptIn(UnstableApi::class)
class CachingSwitchFactory(ctx: Context) : androidx.media3.datasource.DataSource.Factory {
    private val app = ctx.applicationContext
    private val cached = VideoCache.factory(app)
    private val direct = DefaultDataSource.Factory(app)

    override fun createDataSource(): androidx.media3.datasource.DataSource = Switch()

    private inner class Switch : androidx.media3.datasource.DataSource {
        private var current: androidx.media3.datasource.DataSource? = null
        private val listeners = ArrayList<androidx.media3.datasource.TransferListener>()

        override fun addTransferListener(l: androidx.media3.datasource.TransferListener) { listeners.add(l) }

        override fun open(spec: androidx.media3.datasource.DataSpec): Long {
            val ds = if (spec.key?.startsWith("drive:") == true) cached.createDataSource() else direct.createDataSource()
            listeners.forEach { ds.addTransferListener(it) }
            current = ds
            return ds.open(spec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int) = current!!.read(buffer, offset, length)
        override fun getUri() = current?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()
        override fun close() {
            try { current?.close() } finally { current = null }
        }
    }
}
