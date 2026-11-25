package com.github.mytv.dv.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.VisibleForTesting
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import com.github.mytv.dv.domain.playback.VideoQuality
import java.io.Closeable
import java.io.IOException
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Bounded best-effort preloading; failures never interrupt foreground playback. */
@UnstableApi
class VideoPreloader(
    private val cache: MediaCache,
    val config: DeviceMemoryPolicy.PreloadConfig = DeviceMemoryPolicy.resolvePreloadConfig(cache.context),
) : Closeable {

    constructor(context: Context, cache: MediaCache) : this(
        cache = cache,
        config = DeviceMemoryPolicy.resolvePreloadConfig(context),
    )

    private val executor = Executors.newFixedThreadPool(config.threadCount.coerceAtLeast(1))
    // Reusable per-worker copy buffer avoids allocating a fresh 128 KB LOS ByteArray
    // inside Media3's CacheWriter on every single preloaded video (API 1 compatible for minSdk 23).
    private val workerCopyBuffer = object : ThreadLocal<ByteArray>() {
        override fun initialValue(): ByteArray = ByteArray(PRELOAD_COPY_BUFFER_BYTES)
    }

    init {
        register(this)
    }

    private class PendingPreload(
        val quality: VideoQuality,
        val cancelOperation: AtomicReference<(() -> Unit)?>,
        val workerThread: AtomicReference<Thread?>,
        val isCancelled: AtomicBoolean,
        val succeeded: AtomicBoolean,
        var future: Future<*>,
    ) {
        fun cancelNow() {
            isCancelled.set(true)
            runCatching { cancelOperation.get()?.invoke() }
            OkHttpStreamingDataSource.cancelCallsForThread(workerThread.get())
            future.cancel(true)
        }
    }

    private val pending = LinkedHashMap<String, PendingPreload>()
    private var lastWindowKeys: List<String> = emptyList()
    private var lastQuality: VideoQuality = VideoQuality.AUTO
    @Volatile private var isClosed = false
    private val failures = AtomicInteger(0)
    private val activeTasks = AtomicInteger(0)

    val failureCount: Int get() = failures.get()
    val activeTaskCount: Int get() = activeTasks.get()

    @JvmOverloads
    @Synchronized
    fun preload(urls: List<String>, quality: VideoQuality = VideoQuality.AUTO) {
        if (isClosed || cache.isClosed) return
        val windowEntries = LinkedHashMap<String, Pair<String, Uri>>()
        val windowLimit = config.windowSize.coerceAtLeast(1)
        for (rawUrl in urls.distinct().take(windowLimit + 4)) {
            val uri = rawUrl.toUri()
            if (uri.scheme !in setOf("https", "http") || uri.host.isNullOrBlank()) continue
            val normalizedKey = MediaCache.normalizeCacheKey(rawUrl)
            if (normalizedKey !in windowEntries) {
                windowEntries[normalizedKey] = rawUrl to uri
                if (windowEntries.size >= windowLimit) break
            }
        }
        val nextKeys = windowEntries.keys.toList()

        // Explicit identical-window replacement cancels and re-runs in-flight tasks, whereas
        // sliding-window transitions keep still-relevant in-flight and completed tasks intact.
        if (nextKeys.isNotEmpty() && nextKeys == lastWindowKeys && quality == lastQuality &&
            pending.values.any { !it.future.isDone }
        ) {
            cancel()
        } else {
            val iterator = pending.entries.iterator()
            while (iterator.hasNext()) {
                val (key, entry) = iterator.next()
                val shouldKeep = key in windowEntries &&
                    entry.quality == quality &&
                    !entry.isCancelled.get() &&
                    (!entry.future.isDone || entry.succeeded.get())
                if (!shouldKeep) {
                    entry.cancelNow()
                    iterator.remove()
                }
            }
        }

        lastWindowKeys = nextKeys
        lastQuality = quality

        for ((normalizedKey, target) in windowEntries) {
            if (normalizedKey in pending) continue
            val (url, uri) = target
            val isCancelled = AtomicBoolean(false)
            val succeeded = AtomicBoolean(false)
            val cancelOperation = AtomicReference<(() -> Unit)?>(null)
            val workerThread = AtomicReference<Thread?>(null)
            val future = executor.submit {
                if (isCancelled.get() || isClosed || cache.isClosed) return@submit
                workerThread.set(Thread.currentThread())
                activeTasks.incrementAndGet()
                try {
                    val resolution = MediaTypeResolver(cache).resolve(uri, isCancelled = isCancelled::get)
                    val remainingBytes = config.maxPreloadBytes - resolution.probeBytes
                    if (remainingBytes <= 0) {
                        succeeded.set(true)
                        return@submit
                    }
                    if (resolution.isHls) {
                        val task = HlsPreloadTask(cache, uri, remainingBytes, quality)
                        cancelOperation.set(task::cancel)
                        if (isCancelled.get()) task.cancel()
                        task.preload()
                    } else {
                        // A replacement waits for the cancelled writer's span instead of bypassing it.
                        val source = cache.createDataSourceFactory()
                            .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE or CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                            .createDataSource()
                        val writer = CacheWriter(
                            source,
                            DataSpec.Builder().setUri(uri).setLength(remainingBytes).build(),
                            workerCopyBuffer.get(),
                            null,
                        )
                        cancelOperation.set(writer::cancel)
                        if (isCancelled.get()) writer.cancel()
                        writer.cache()
                        cache.rememberMediaType(url, MediaTypeResolver.PROGRESSIVE_TYPE)
                    }
                    if (!isCancelled.get()) {
                        succeeded.set(true)
                    }
                } catch (_: IOException) {
                    if (!isCancelled.get() && !isClosed && !cache.isClosed) {
                        failures.incrementAndGet()
                    }
                } catch (_: IllegalStateException) {
                    // Guard against concurrent SimpleCache release during teardown.
                } finally {
                    workerThread.set(null)
                    activeTasks.decrementAndGet()
                }
            }
            pending[normalizedKey] = PendingPreload(
                quality = quality,
                cancelOperation = cancelOperation,
                workerThread = workerThread,
                isCancelled = isCancelled,
                succeeded = succeeded,
                future = future,
            )
        }
    }

    @Synchronized
    fun cancel() {
        pending.values.forEach(PendingPreload::cancelNow)
        pending.clear()
        lastWindowKeys = emptyList()
    }

    @Synchronized
    override fun close() {
        if (isClosed) return
        isClosed = true
        unregister(this)
        cancel()
        runCatching { executor.shutdownNow() }
    }

    internal companion object {
        const val DEFAULT_WINDOW_SIZE = 10
        const val DEFAULT_PRELOAD_BYTES = 2L * 1024 * 1024
        private const val PRELOAD_COPY_BUFFER_BYTES = 64 * 1024

        private val activeInstances = Collections.newSetFromMap(WeakHashMap<VideoPreloader, Boolean>())

        private fun register(instance: VideoPreloader) {
            synchronized(activeInstances) { activeInstances.add(instance) }
        }

        private fun unregister(instance: VideoPreloader) {
            synchronized(activeInstances) { activeInstances.remove(instance) }
        }

        /**
         * Cancels all in-flight preloading downloads across all active instances.
         * Triggered by MyDvApplication.onTrimMemory.
         */
        fun cancelAll() {
            val targets = synchronized(activeInstances) { activeInstances.toList() }
            targets.forEach { runCatching { it.cancel() } }
        }

        @VisibleForTesting
        internal fun activeInstanceCount(): Int = synchronized(activeInstances) { activeInstances.size }

        @VisibleForTesting
        internal fun clearRegistry() = synchronized(activeInstances) { activeInstances.clear() }
    }
}
