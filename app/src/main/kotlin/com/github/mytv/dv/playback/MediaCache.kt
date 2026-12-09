package com.github.mytv.dv.playback

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.Closeable
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@UnstableApi
class MediaCache(
    val context: Context,
    cacheDirectory: File = File(context.applicationContext?.cacheDir ?: context.cacheDir, "video-media"),
    val maxCacheBytes: Long = DeviceMemoryPolicy.resolveMediaCacheDiskBytes(context),
    private val cookieProvider: () -> String? = { null },
) : Closeable {
    // One cache instance per process; player and preloader share it.
    val appContext: Context = context.applicationContext ?: context
    private val database = StandaloneDatabaseProvider(appContext)
    private val cache = SimpleCache(
        cacheDirectory,
        LeastRecentlyUsedCacheEvictor(maxCacheBytes),
        database,
    )
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private val closed = AtomicBoolean(false)

    internal val cacheKeyFactory = CacheKeyFactory { dataSpec ->
        dataSpec.key ?: normalizeCacheKey(dataSpec.uri.toString())
    }

    internal val isClosed: Boolean get() = closed.get()

    val sizeBytes: Long
        get() = if (closed.get()) 0L else runCatching { cache.cacheSpace }.getOrDefault(0L)

    fun getCachedByteCount(url: String): Long {
        if (closed.get()) return 0L
        val key = normalizeCacheKey(url)
        return runCatching { cache.getCachedBytes(key, 0, Long.MAX_VALUE) }.getOrDefault(0L)
    }

    internal fun isResourceFullyCached(url: String): Boolean {
        if (closed.get()) return false
        val key = normalizeCacheKey(url)
        return runCatching {
            val length = cache.getContentMetadata(key).get(ContentMetadata.KEY_CONTENT_LENGTH, -1L)
            length > 0L && cache.getCachedBytes(key, 0, length) >= length
        }.getOrDefault(false)
    }

    internal fun readMediaType(url: String): String? {
        if (closed.get()) return null
        val key = normalizeCacheKey(url)
        return runCatching {
            if (cache.getCachedBytes(key, 0, Long.MAX_VALUE) > 0) {
                cache.getContentMetadata(key).get(MEDIA_TYPE_KEY, null as String?)
            } else {
                null
            }
        }.getOrNull()
    }

    internal fun rememberMediaType(url: String, type: String) {
        if (closed.get()) return
        val key = normalizeCacheKey(url)
        runCatching {
            if (cache.getCachedBytes(key, 0, Long.MAX_VALUE) > 0) {
                cache.applyContentMetadataMutations(key, ContentMetadataMutations().set(MEDIA_TYPE_KEY, type))
            }
        }
    }

    fun clear() {
        if (closed.get()) return
        runCatching {
            cache.keys.toList().forEach { key ->
                runCatching { cache.removeResource(key) }
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { httpClient.dispatcher.cancelAll() }
        runCatching { httpClient.connectionPool.evictAll() }
        runCatching { httpClient.dispatcher.executorService.shutdown() }
        runCatching { cache.release() }
        runCatching { database.close() }
    }

    fun createDataSourceFactory(): CacheDataSource.Factory = CacheDataSource.Factory()
        .setCache(cache)
        .setCacheKeyFactory(cacheKeyFactory)
        .setUpstreamDataSourceFactory(createStreamingDataSourceFactory())
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    /** Live playlist URLs are mutable. Fetch them afresh instead of replaying a cached window. */
    fun createStreamingDataSourceFactory(): DataSource.Factory =
        OkHttpStreamingDataSource.Factory(httpClient, cookieProvider)

    internal companion object {
        @Deprecated("Replaced by dynamic capacity from DeviceMemoryPolicy")
        const val DEFAULT_MAX_CACHE_BYTES = 200L * 1024 * 1024
        private const val MEDIA_TYPE_KEY = "custom_mydv_media_type"
        private val PATH_SIGNED_PREFIX_REGEX = Regex("^/[0-9a-fA-F]{32}/[0-9a-fA-F]{8}(/video/.*)$")

        private val VOLATILE_QUERY_PARAMS = setOf(
            "x-expires",
            "x-signature",
            "x-tos-signature",
            "x-tos-expires",
            "x-tos-date",
            "x-tos-security-token",
            "sign",
            "signature",
            "_signature",
            "a_bogus",
            "x-bogus",
            "mstoken",
            "ts",
            "timestamp",
            "expires",
            "expire",
            "wssecret",
            "wstime",
            "txsecret",
            "txtime",
            "dy_q",
            "l",
            "req_id",
        )

        fun normalizeCacheKey(url: String): String {
            val httpUrl = url.toHttpUrlOrNull() ?: return url
            val hasVolatileParam = (0 until httpUrl.querySize).any { index ->
                httpUrl.queryParameterName(index).lowercase(Locale.ROOT) in VOLATILE_QUERY_PARAMS
            }
            val isDouyinDomain = OkHttpStreamingDataSource.isTrustedDouyinHost(httpUrl.host)
            if (!hasVolatileParam && !isDouyinDomain) return url

            val normalizedHost = httpUrl.host.lowercase(Locale.ROOT)
            val defaultPort = HttpUrl.defaultPort(httpUrl.scheme)
            val portSuffix = if (httpUrl.port != defaultPort) ":${httpUrl.port}" else ""
            val rawPath = httpUrl.encodedPath
            val normalizedPath = if (isDouyinDomain) {
                PATH_SIGNED_PREFIX_REGEX.matchEntire(rawPath)?.groupValues?.getOrNull(1) ?: rawPath
            } else {
                rawPath
            }

            val stableParams = ArrayList<Pair<String, String?>>(httpUrl.querySize)
            for (index in 0 until httpUrl.querySize) {
                val name = httpUrl.queryParameterName(index)
                if (name.lowercase(Locale.ROOT) !in VOLATILE_QUERY_PARAMS) {
                    stableParams += name to httpUrl.queryParameterValue(index)
                }
            }
            stableParams.sortWith(compareBy<Pair<String, String?>> { it.first }.thenBy { it.second.orEmpty() })
            val normalizedUrl = httpUrl.newBuilder()
                .encodedPath(normalizedPath)
                .query(null)
                .apply {
                    stableParams.forEach { (name, value) ->
                        addQueryParameter(name, value)
                    }
                }
                .build()
            val querySuffix = normalizedUrl.encodedQuery?.let { "?$it" }.orEmpty()
            return "mydv-cache://$normalizedHost$portSuffix$normalizedPath$querySuffix"
        }
    }
}
