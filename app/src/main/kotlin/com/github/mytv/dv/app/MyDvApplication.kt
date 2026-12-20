package com.github.mytv.dv.app

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Handler
import android.os.Looper
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.github.mytv.dv.BuildConfig
import com.github.mytv.dv.auth.EncryptedSessionStore
import com.github.mytv.dv.auth.PreferencesGuestSessionStore
import com.github.mytv.dv.auth.SessionRepository
import com.github.mytv.dv.feature.auth.clearDouyinWebViewSessionData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.github.mytv.dv.data.ApplicationServices
import com.github.mytv.dv.domain.search.SearchHistoryRepository
import com.github.mytv.dv.feature.browser.PreferencesInteractionStateStore
import com.github.mytv.dv.feature.browser.PreferencesRecommendationHistoryStore
import com.github.mytv.dv.feature.player.MediaPreloadCoordinator
import com.github.mytv.dv.feature.search.PreferencesSearchHistoryStore
import com.github.mytv.dv.network.WebClientProfile
import com.github.mytv.dv.playback.DeviceMemoryPolicy
import com.github.mytv.dv.playback.MediaCache
import com.github.mytv.dv.playback.VideoPreloader
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

@androidx.media3.common.util.UnstableApi
open class MyDvApplication : Application(), ImageLoaderFactory {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val services: ApplicationServices by lazy {
        createServices().also { created ->
            created.setOnCookiesRotatedListener { origin, updates ->
                applicationScope.launch {
                    sessions.updateRotatedCookies(origin, updates)
                }
            }
        }
    }
    val sessions: SessionRepository by lazy {
        SessionRepository(
            EncryptedSessionStore(this),
            prepareCookie = services.sessionBootstrap::prepareCookie,
            prepareGuestCookie = services.sessionBootstrap::prepareGuestCookie,
            guestStore = PreferencesGuestSessionStore(this),
            fetchCurrentUser = services.videos::fetchCurrentUser,
        )
    }
    private val _mediaCache = lazy { MediaCache(this, cookieProvider = { sessions.activeCookieHeader }) }
    val mediaCache: MediaCache get() = _mediaCache.value

    private val _videoPreloader = lazy { VideoPreloader(this, mediaCache) }
    val videoPreloader: VideoPreloader get() = _videoPreloader.value

    val searchHistory by lazy { SearchHistoryRepository(PreferencesSearchHistoryStore(this)) }
    val interactionState by lazy { PreferencesInteractionStateStore(this) }
    private val _recommendationHistory = lazy { PreferencesRecommendationHistoryStore(this) }
    val recommendationHistory: PreferencesRecommendationHistoryStore get() = _recommendationHistory.value

    private val imageHttpClient by lazy { createImageHttpClient() }
    private var activeImageLoader: ImageLoader? = null

    protected open fun createServices(): ApplicationServices = ApplicationServices(
        recommendationConcurrency = DeviceMemoryPolicy.resolveRecommendationConcurrency(
            DeviceMemoryPolicy.resolveTier(this),
        ),
    )

    override fun newImageLoader(): ImageLoader {
        val budget = ImageCacheBudget.resolve(this)
        val loader = ImageLoader.Builder(this)
            .okHttpClient(imageHttpClient)
            .memoryCache {
                // Use explicit bytes derived from standard memoryClass (not largeMemoryClass)
                // so android:largeHeap="true" does not silently double Coil's bitmap cache on 2GB TVs.
                MemoryCache.Builder(this)
                    .maxSizeBytes(budget.memoryBytes)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve(IMAGE_DISK_CACHE_DIR))
                    .maxSizeBytes(budget.diskBytes)
                    .build()
            }
            .crossfade(IMAGE_CROSSFADE_MILLIS)
            .allowRgb565(true)
            .build()
        activeImageLoader = loader
        return loader
    }

    fun flushPendingRecommendationHistoryAsync() {
        if (_recommendationHistory.isInitialized()) {
            runCatching { _recommendationHistory.value.flushPendingWritesAsync() }
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (shouldFlushRecommendationHistory(level)) {
            flushPendingRecommendationHistoryAsync()
        }
        if (shouldTrimInMemoryCaches(level)) {
            // 1. Cancel in-flight background preloads and release pending in-memory demuxed sources
            runCatching {
                if (_videoPreloader.isInitialized()) {
                    _videoPreloader.value.cancel()
                }
                VideoPreloader.cancelAll()
                MediaPreloadCoordinator.clearAll()
            }
            // 2. Clear in-memory bitmap cache from Coil
            runCatching {
                activeImageLoader?.memoryCache?.clear()
            }
        }
        // Only evict the persistent SimpleCache disk index when the OS reaches
        // TRIM_MEMORY_COMPLETE; dispatch off the main thread to avoid ANRs on slow eMMC storage.
        if (shouldClearDiskMediaCache(level) && _mediaCache.isInitialized()) {
            applicationScope.launch {
                runCatching { _mediaCache.value.clear() }
            }
        }
    }

    /**
     * Clears all locally cached user footprints (preloads, media disk segments, image caches,
     * and WebView cookies/storage) on sign-out or session expiration without eagerly initializing
     * unused media caches.
     */
    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun clearUserFootprints() {
        runCatching {
            if (_videoPreloader.isInitialized()) {
                _videoPreloader.value.cancel()
            }
            VideoPreloader.cancelAll()
            MediaPreloadCoordinator.clearAll(clearFailures = true)
        }
        if (_mediaCache.isInitialized()) {
            runCatching { _mediaCache.value.clear() }
        }
        runCatching {
            activeImageLoader?.memoryCache?.clear()
        }
        runCatching {
            activeImageLoader?.diskCache?.clear()
        }
        runCatching {
            Handler(Looper.getMainLooper()).post {
                clearDouyinWebViewSessionData()
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
    }

    /**
     * Device-aware image cache sizing. Low-RAM projectors (e.g. 2 GB devices whose
     * per-app heap is ~192 MB) cannot afford a quarter of their heap as decoded
     * bitmaps plus a large disk cache; high-end boxes can.
     */
    internal data class ImageCacheBudget(
        val memoryPercent: Double,
        val diskBytes: Long,
        val memoryBytes: Int = DEFAULT_LOW_MEMORY_CACHE_BYTES,
    ) {
        internal companion object {
            fun resolve(
                context: Context,
                diskOverrideMb: Int = BuildConfig.IMAGE_CACHE_OVERRIDE_MB,
            ): ImageCacheBudget {
                val snapshot = DeviceMemoryPolicy.readSnapshot(context)
                val tier = DeviceMemoryPolicy.resolveTier(snapshot)
                val (percent, diskBytes) = when (tier) {
                    DeviceMemoryPolicy.MemoryTier.LOW -> LOW_MEMORY_PERCENT to LOW_MEMORY_DISK_BYTES
                    DeviceMemoryPolicy.MemoryTier.MID -> MID_MEMORY_PERCENT to MID_MEMORY_DISK_BYTES
                    DeviceMemoryPolicy.MemoryTier.HIGH -> HIGH_MEMORY_PERCENT to HIGH_MEMORY_DISK_BYTES
                }
                val standardHeapBytes = snapshot.memoryClassMb.coerceAtLeast(64).toLong() * 1024L * 1024L
                val memoryBytes = (standardHeapBytes * percent)
                    .toLong()
                    .coerceIn(MIN_MEMORY_CACHE_BYTES, MAX_MEMORY_CACHE_BYTES)
                    .toInt()
                val resolvedDiskBytes = if (diskOverrideMb > 0) {
                    diskOverrideMb.toLong() * 1024L * 1024L
                } else {
                    diskBytes
                }
                return ImageCacheBudget(
                    memoryPercent = percent,
                    diskBytes = resolvedDiskBytes,
                    memoryBytes = memoryBytes,
                )
            }

            private const val LOW_MEMORY_PERCENT = 0.10
            private const val MID_MEMORY_PERCENT = 0.15
            private const val HIGH_MEMORY_PERCENT = 0.25
            private const val DEFAULT_LOW_MEMORY_CACHE_BYTES = 12 * 1024 * 1024
            private const val MIN_MEMORY_CACHE_BYTES = 8L * 1024L * 1024L
            private const val MAX_MEMORY_CACHE_BYTES = 128L * 1024L * 1024L
            private const val LOW_MEMORY_DISK_BYTES = 64L * 1024L * 1024L
            private const val MID_MEMORY_DISK_BYTES = 96L * 1024L * 1024L
            private const val HIGH_MEMORY_DISK_BYTES = 128L * 1024L * 1024L
        }
    }

    internal companion object {
        @Suppress("DEPRECATION")
        fun shouldFlushRecommendationHistory(level: Int): Boolean =
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW

        @Suppress("DEPRECATION")
        fun shouldTrimInMemoryCaches(level: Int): Boolean =
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW

        @Suppress("DEPRECATION")
        fun shouldClearDiskMediaCache(level: Int): Boolean =
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE

        private const val IMAGE_DISK_CACHE_DIR = "image_cache"
        private const val IMAGE_CROSSFADE_MILLIS = 120
        private const val REFERER_URL = "https://www.douyin.com/"
        private const val ORIGIN_URL = "https://www.douyin.com"
        private const val MAX_REDIRECTS = 5
        private val DOUYIN_IMAGE_HOST_SUFFIXES = listOf(
            "douyinpic.com",
            "byteimg.com",
            "douyincdn.com",
            "douyin.com",
            "amemv.com",
            "snssdk.com",
            "pstatp.com",
            "toutiaoimg.com",
            "ibytedtos.com",
            "zijieapi.com",
        )

        internal fun isDouyinImageHost(host: String): Boolean {
            val normalized = host.lowercase()
            return DOUYIN_IMAGE_HOST_SUFFIXES.any { suffix ->
                normalized == suffix || normalized.endsWith(".$suffix")
            }
        }

        internal fun prepareImageRequest(original: Request): Request {
            val url = original.url
            val upgradedUrl = if (url.scheme == "http" && isDouyinImageHost(url.host)) {
                url.newBuilder().scheme("https").build()
            } else {
                url
            }
            return original.newBuilder()
                .url(upgradedUrl)
                .header("User-Agent", WebClientProfile.USER_AGENT)
                .header("Referer", REFERER_URL)
                .header("Origin", ORIGIN_URL)
                .build()
        }

        internal fun createImageHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor { chain ->
                var current = prepareImageRequest(chain.request())
                for (redirectCount in 0..MAX_REDIRECTS) {
                    val response = chain.proceed(current)
                    if (response.code !in setOf(301, 302, 303, 307, 308)) return@addInterceptor response
                    val location = response.header("Location") ?: return@addInterceptor response
                    val nextUrl = current.url.resolve(location) ?: return@addInterceptor response
                    if (current.url.scheme == "https" && nextUrl.scheme == "http") {
                        response.close()
                        throw IOException("Refusing HTTPS to HTTP downgrade redirect for image load")
                    }
                    if (redirectCount == MAX_REDIRECTS) {
                        response.close()
                        throw IOException("Too many image redirects")
                    }
                    response.close()
                    val targetUrl = if (nextUrl.scheme == "http" && isDouyinImageHost(nextUrl.host)) {
                        nextUrl.newBuilder().scheme("https").build()
                    } else {
                        nextUrl
                    }
                    current = current.newBuilder().url(targetUrl).get().build()
                }
                throw IOException("Too many image redirects")
            }
            .build()
    }
}
