package app.aether.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.SimpleCache
import app.aether.core.model.MediaId
import app.aether.core.model.Outcome
import app.aether.core.model.Stream
import app.aether.core.model.StreamPurpose
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.TreeSet

/**
 * Songs saved as they're heard, so they play again without a connection. Apart from the keep
 * ([AudioStore]): this one has a size the listener chooses, and the longest unheard song goes first.
 *
 * A copy is filed under its song and its encoding (`song:<id>|<stream's key>`), so bytes of two
 * encodings are never mixed. Only a copy that's whole is played without asking the source.
 */
@OptIn(UnstableApi::class)
object SongCache {
    private const val PREFIX = "song:"
    private val evictor = SizeEvictor()

    @Volatile private var cache: SimpleCache? = null

    // In noBackupFilesDir: Android doesn't clear it on its own, and it stays out of the phone's backup.
    internal fun of(context: Context): SimpleCache = cache ?: synchronized(this) {
        cache ?: SimpleCache(File(context.applicationContext.noBackupFilesDir, "songs"), evictor, AudioStore.database(context))
            .also { cache = it }
    }

    /** The most it may hold, taking effect at once. Off the main thread. */
    fun setLimit(context: Context, megabytes: Int) {
        val store = of(context)
        synchronized(store) {
            evictor.max = megabytes * 1024L * 1024
            evictor.trim(store, keep = null, incoming = 0)
        }
    }

    /** Bytes held now. Off the main thread. */
    fun used(context: Context): Long = runCatching { of(context).cacheSpace }.getOrDefault(0L)

    /** Everything saved, gone. Off the main thread. */
    fun clear(context: Context) {
        val store = of(context)
        store.keys.toList().forEach(store::removeResource)
    }

    internal fun forget(context: Context, id: MediaId) {
        val store = of(context)
        store.keys.filter { it.startsWith("$PREFIX${id.value}|") }.forEach(store::removeResource)
    }

    internal fun keyFor(id: MediaId, stream: Stream): String? =
        if (stream.manifest == Stream.Manifest.NONE && Uri.parse(stream.url).scheme?.startsWith("http") == true) {
            "$PREFIX${id.value}|${stream.cacheKey}"
        } else {
            null
        }

    /** The key of a whole saved copy of [id], if there is one. */
    internal fun wholeKey(context: Context, id: MediaId): String? = runCatching {
        val store = of(context)
        store.keys.firstOrNull { key ->
            if (!key.startsWith("$PREFIX${id.value}|")) return@firstOrNull false
            val length = ContentMetadata.getContentLength(store.getContentMetadata(key))
            length > 0 && store.isCached(key, 0, length)
        }
    }.getOrNull()

    /** [network], saving what's read through it under a song's key; everything else passes straight by. */
    internal fun saving(context: Context, network: DataSource.Factory): DataSource.Factory {
        // What's below (Automix's cache) knows the stream by its own key.
        val below = ResolvingDataSource.Factory(network) { spec ->
            spec.buildUpon().setKey(spec.key?.substringAfter('|')).build()
        }
        val saved = CacheDataSource.Factory()
            .setCache(of(context))
            .setUpstreamDataSourceFactory(below)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        return DataSource.Factory { Either(saved.createDataSource(), network.createDataSource()) }
    }

    /**
     * Fetches whatever of [id] the player didn't, so a song skipped partway is saved too. While the
     * player is still reading it, this waits its turn.
     */
    internal suspend fun finish(context: Context, env: PlaybackEnvironment, id: MediaId) = withContext(Dispatchers.IO) {
        if (env.keptFile(id) != null || wholeKey(context, id) != null) return@withContext
        val stream = (env.stream(id, StreamPurpose.LISTEN) as? Outcome.Ok)?.value ?: return@withContext
        val key = keyFor(id, stream) ?: return@withContext
        runCatching {
            val network = ChunkedDataSource(
                DefaultDataSource.Factory(context.applicationContext, AudioStore.http(env)).createDataSource(),
                CHUNK_BYTES,
            )
            val spec = DataSpec.Builder().setUri(stream.url).setHttpRequestHeaders(stream.headers).setKey(key).build()
            CacheWriter(CacheDataSource(of(context), network, CacheDataSource.FLAG_BLOCK_ON_CACHE), spec, null, null).cache()
        }
    }

    /** A song's key goes through the cache; anything else (a file, a manifest) doesn't. */
    private class Either(private val saved: DataSource, private val direct: DataSource) : DataSource {
        private var open: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            saved.addTransferListener(transferListener)
            direct.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val source = if (dataSpec.key?.startsWith(PREFIX) == true) saved else direct
            open = source
            return source.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = checkNotNull(open).read(buffer, offset, length)

        override fun getUri(): Uri? = open?.uri

        override fun getResponseHeaders(): Map<String, List<String>> = open?.responseHeaders ?: emptyMap()

        override fun close() {
            open?.close()
            open = null
        }
    }

    /** Past [max] the least recently heard song goes, whole: half a song is no use offline. */
    private class SizeEvictor : CacheEvictor {
        @Volatile var max = 1024L * 1024 * 1024
        private var total = 0L
        private val spans = TreeSet<CacheSpan> { a, b ->
            val byTime = a.lastTouchTimestamp.compareTo(b.lastTouchTimestamp)
            if (byTime != 0) byTime else a.compareTo(b)
        }

        override fun requiresCacheSpanTouches() = true

        override fun onCacheInitialized() = Unit

        override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
            trim(cache, key, if (length == C.LENGTH_UNSET.toLong()) 0 else length)
        }

        override fun onSpanAdded(cache: Cache, span: CacheSpan) {
            if (spans.add(span)) total += span.length
        }

        override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
            if (spans.remove(span)) total -= span.length
        }

        override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
            onSpanRemoved(cache, oldSpan)
            onSpanAdded(cache, newSpan)
        }

        fun trim(cache: Cache, keep: String?, incoming: Long) {
            while (total + incoming > max) {
                val oldest = spans.firstOrNull { it.key != keep } ?: return
                cache.removeResource(oldest.key)
            }
        }
    }
}
