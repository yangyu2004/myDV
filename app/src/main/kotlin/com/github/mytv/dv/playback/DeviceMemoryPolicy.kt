package com.github.mytv.dv.playback

import android.app.ActivityManager
import android.content.Context
import androidx.annotation.VisibleForTesting
import com.github.mytv.dv.BuildConfig

/**
 * Evaluates the runtime hardware and memory capacity of the Android host,
 * tiering disk cache, player memory buffers, and preloading concurrency to
 * prevent OOMs and UI stutter on low-RAM projectors (e.g. Coocaa 3H352_C10 / Hi3751V350).
 */
object DeviceMemoryPolicy {

    /**
     * Memory tier classification.
     */
    enum class MemoryTier {
        /** Low-RAM devices (<= 2GB RAM, or isLowRamDevice=true, or memoryClass <= 128MB) */
        LOW,

        /** Mid-tier devices (3-4GB RAM, memoryClass <= 256MB) */
        MID,

        /** High-tier devices (> 4GB RAM and memoryClass > 256MB) */
        HIGH,
    }

    /**
     * Configuration for Media3 in-memory PreloadMediaSource demux/sample warming.
     * Pre-demuxes upcoming VOD items without allocating a second hardware video decoder.
     */
    data class SourcePreloadPolicy(
        val maxAheadItems: Int,
        val primaryDurationMs: Long,
        val secondaryDurationMs: Long,
    ) {
        companion object {
            // Low-RAM (e.g. 2GB Hi3751V350): only +1 item, 1.5s demuxed samples (~0.6-1.2MB in shared Allocator).
            val LOW = SourcePreloadPolicy(maxAheadItems = 1, primaryDurationMs = 1_500L, secondaryDurationMs = 0L)
            // Mid-RAM (3-4GB): +1 loaded to 2.0s, +2 tracks-selected (0ms sample duration).
            val MID = SourcePreloadPolicy(maxAheadItems = 2, primaryDurationMs = 2_000L, secondaryDurationMs = 0L)
            // High-RAM (>4GB): +1 loaded to 2.5s, +2 loaded to 1.0s.
            val HIGH = SourcePreloadPolicy(maxAheadItems = 2, primaryDurationMs = 2_500L, secondaryDurationMs = 1_000L)
        }
    }

    /**
     * Configuration for video preloader concurrency and window capacity.
     */
    data class PreloadConfig(
        val threadCount: Int,
        val maxPreloadBytes: Long,
        val windowSize: Int,
    ) {
        companion object {
            val LOW = PreloadConfig(threadCount = 1, maxPreloadBytes = 3L * 1024L * 1024L, windowSize = 2)
            val MID = PreloadConfig(threadCount = 2, maxPreloadBytes = 4L * 1024L * 1024L, windowSize = 3)
            val HIGH = PreloadConfig(threadCount = 2, maxPreloadBytes = 6L * 1024L * 1024L, windowSize = 5)
        }
    }

    /**
     * Snapshot of the physical and virtual memory metrics of a device.
     */
    data class DeviceMemorySnapshot(
        val isLowRamDevice: Boolean,
        val totalMemBytes: Long,
        val memoryClassMb: Int,
    )

    // Memory capacity thresholds
    const val TWO_GB_BYTES = 2L * 1024L * 1024L * 1024L
    const val FOUR_GB_BYTES = 4L * 1024L * 1024L * 1024L
    const val LOW_MEMORY_CLASS_MAX = 128
    const val MID_MEMORY_CLASS_MAX = 256

    // Default fallbacks when system service is inaccessible
    private const val DEFAULT_MEMORY_CLASS_FALLBACK = LOW_MEMORY_CLASS_MAX
    private const val DEFAULT_TOTAL_MEM_FALLBACK = TWO_GB_BYTES

    // MediaCache Disk Limits (stored on internal flash, zero Java heap cost)
    const val DISK_CACHE_LOW_BYTES = 256L * 1024L * 1024L   // 256 MB
    const val DISK_CACHE_MID_BYTES = 384L * 1024L * 1024L   // 384 MB
    const val DISK_CACHE_HIGH_BYTES = 512L * 1024L * 1024L  // 512 MB

    // Player Memory Buffer Caps (LoadControl targetBufferBytes)
    const val TARGET_BUFFER_LOW_BYTES = 10 * 1024 * 1024    // 10 MB (256 MB disk cache handles long-video retention cleanly without Dalvik GC pressure)
    const val TARGET_BUFFER_MID_BYTES = 20 * 1024 * 1024    // 20 MB
    const val TARGET_BUFFER_HIGH_BYTES = 32 * 1024 * 1024   // 32 MB

    // Player Buffer Durations (minBufferMs, maxBufferMs)
    val BUFFER_DURATIONS_LOW_MS = Pair(8_000, 22_000)
    val BUFFER_DURATIONS_MID_MS = Pair(12_000, 32_000)
    val BUFFER_DURATIONS_HIGH_MS = Pair(15_000, 40_000)

    /**
     * Abstraction to read hardware memory snapshot from Context, allowing
     * direct injection during unit and integration testing.
     */
    fun interface MemorySnapshotReader {
        fun readSnapshot(context: Context): DeviceMemorySnapshot
    }

    private val defaultReader = MemorySnapshotReader { context ->
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return@runCatching DeviceMemorySnapshot(
                    isLowRamDevice = true,
                    totalMemBytes = DEFAULT_TOTAL_MEM_FALLBACK,
                    memoryClassMb = DEFAULT_MEMORY_CLASS_FALLBACK,
                )
            val memoryInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memoryInfo)
            DeviceMemorySnapshot(
                isLowRamDevice = am.isLowRamDevice,
                totalMemBytes = memoryInfo.totalMem,
                memoryClassMb = am.memoryClass,
            )
        }.getOrElse {
            DeviceMemorySnapshot(
                isLowRamDevice = true,
                totalMemBytes = DEFAULT_TOTAL_MEM_FALLBACK,
                memoryClassMb = DEFAULT_MEMORY_CLASS_FALLBACK,
            )
        }
    }

    @Volatile
    @VisibleForTesting
    internal var memorySnapshotReader: MemorySnapshotReader = defaultReader

    @Volatile
    @VisibleForTesting
    internal var diskCacheOverrideMb: Int = BuildConfig.DISK_CACHE_OVERRIDE_MB

    @Volatile
    @VisibleForTesting
    internal var targetBufferOverrideMb: Int = BuildConfig.TARGET_BUFFER_OVERRIDE_MB

    @VisibleForTesting
    internal fun resetReader() {
        memorySnapshotReader = defaultReader
        diskCacheOverrideMb = BuildConfig.DISK_CACHE_OVERRIDE_MB
        targetBufferOverrideMb = BuildConfig.TARGET_BUFFER_OVERRIDE_MB
    }

    /**
     * Resolves the [MemoryTier] for a given [DeviceMemorySnapshot].
     *
     * Rule:
     * - Low-RAM: `isLowRamDevice == true` OR `totalMem <= 2GB` OR `memoryClass <= 128`
     * - High-RAM: `totalMem > 4GB` AND `memoryClass > 256`
     * - Mid-RAM: All other devices (`!isLowRamDevice && totalMem <= 4GB && memoryClass <= 256`, plus asymmetric mid-range)
     */
    fun resolveTier(snapshot: DeviceMemorySnapshot): MemoryTier {
        return when {
            snapshot.isLowRamDevice || snapshot.totalMemBytes <= TWO_GB_BYTES || snapshot.memoryClassMb <= LOW_MEMORY_CLASS_MAX -> {
                MemoryTier.LOW
            }
            snapshot.totalMemBytes > FOUR_GB_BYTES && snapshot.memoryClassMb > MID_MEMORY_CLASS_MAX -> {
                MemoryTier.HIGH
            }
            else -> {
                MemoryTier.MID
            }
        }
    }

    /**
     * Resolves the [MemoryTier] from the runtime [Context].
     */
    fun resolveTier(context: Context): MemoryTier {
        return resolveTier(readSnapshot(context))
    }

    /**
     * Resolves the disk cache size in bytes for [MediaCache].
     * Low-RAM: 256MB, Mid-RAM: 384MB, High-RAM: 512MB.
     */
    fun resolveMediaCacheDiskBytes(tier: MemoryTier): Long = when (tier) {
        MemoryTier.LOW -> DISK_CACHE_LOW_BYTES
        MemoryTier.MID -> DISK_CACHE_MID_BYTES
        MemoryTier.HIGH -> DISK_CACHE_HIGH_BYTES
    }

    fun resolveMediaCacheDiskBytes(snapshot: DeviceMemorySnapshot): Long =
        resolveMediaCacheDiskBytes(resolveTier(snapshot))

    fun resolveMediaCacheDiskBytes(context: Context): Long {
        val overrideMb = diskCacheOverrideMb
        if (overrideMb > 0) {
            return overrideMb.toLong() * 1024L * 1024L
        }
        return resolveMediaCacheDiskBytes(resolveTier(context))
    }

    /**
     * Resolves the player memory buffer limit in bytes for ExoPlayer LoadControl.
     * Low-RAM: 10MB, Mid-RAM: 20MB, High-RAM: 32MB.
     */
    fun resolveTargetBufferBytes(tier: MemoryTier): Int = when (tier) {
        MemoryTier.LOW -> TARGET_BUFFER_LOW_BYTES
        MemoryTier.MID -> TARGET_BUFFER_MID_BYTES
        MemoryTier.HIGH -> TARGET_BUFFER_HIGH_BYTES
    }

    fun resolveTargetBufferBytes(snapshot: DeviceMemorySnapshot): Int =
        resolveTargetBufferBytes(resolveTier(snapshot))

    fun resolveTargetBufferBytes(context: Context): Int {
        val overrideMb = targetBufferOverrideMb
        if (overrideMb > 0) {
            return overrideMb * 1024 * 1024
        }
        return resolveTargetBufferBytes(resolveTier(context))
    }

    /**
     * Resolves the playback buffer duration window (minBufferMs to maxBufferMs).
     * Low-RAM: (8_000ms, 22_000ms), Mid-RAM: (12_000ms, 32_000ms), High-RAM: (15_000ms, 40_000ms).
     */
    fun resolveBufferDurationsMs(tier: MemoryTier): Pair<Int, Int> = when (tier) {
        MemoryTier.LOW -> BUFFER_DURATIONS_LOW_MS
        MemoryTier.MID -> BUFFER_DURATIONS_MID_MS
        MemoryTier.HIGH -> BUFFER_DURATIONS_HIGH_MS
    }

    fun resolveBufferDurationsMs(snapshot: DeviceMemorySnapshot): Pair<Int, Int> =
        resolveBufferDurationsMs(resolveTier(snapshot))

    fun resolveBufferDurationsMs(context: Context): Pair<Int, Int> =
        resolveBufferDurationsMs(resolveTier(context))

    /**
     * Resolves how many past/ahead adjacent items to keep inside ExoPlayer's live playlist window.
     * Low-RAM keeps only `(0, 1)` so next-video swipe stays instant without retaining multiple decoded periods.
     */
    fun resolvePlaylistWindowBounds(tier: MemoryTier): Pair<Int, Int> = when (tier) {
        MemoryTier.LOW -> 0 to 1
        MemoryTier.MID -> 1 to 2
        MemoryTier.HIGH -> 1 to 2
    }

    /**
     * Resolves how many upcoming video covers Coil should pre-warm in memory while playing.
     */
    fun resolveCoverPrewarmCount(tier: MemoryTier): Int = when (tier) {
        MemoryTier.LOW -> 1
        MemoryTier.MID -> 2
        MemoryTier.HIGH -> 3
    }

    /**
     * Resolves target decode size (width x height px) for transient player cover placeholders
     * to keep per-swipe Large Object Space (LOS) bitmap allocations bounded on Low-RAM TVs.
     */
    fun resolveCoverTargetSizePx(tier: MemoryTier): Pair<Int, Int> = when (tier) {
        MemoryTier.LOW -> 640 to 360
        MemoryTier.MID -> 800 to 450
        MemoryTier.HIGH -> 960 to 540
    }

    /**
     * Resolves the Media3 PreloadMediaSource policy (ahead count and sample load durations).
     */
    fun resolveSourcePreloadPolicy(tier: MemoryTier): SourcePreloadPolicy = when (tier) {
        MemoryTier.LOW -> SourcePreloadPolicy.LOW
        MemoryTier.MID -> SourcePreloadPolicy.MID
        MemoryTier.HIGH -> SourcePreloadPolicy.HIGH
    }

    fun resolveSourcePreloadPolicy(snapshot: DeviceMemorySnapshot): SourcePreloadPolicy =
        resolveSourcePreloadPolicy(resolveTier(snapshot))

    fun resolveSourcePreloadPolicy(context: Context): SourcePreloadPolicy =
        resolveSourcePreloadPolicy(resolveTier(context))

    /**
     * Resolves the preload policy configuration (threadCount, maxPreloadBytes, windowSize).
     * Low-RAM: (1 thread, 3.0MB, 2 items), Mid-RAM: (2 threads, 4.0MB, 3 items), High-RAM: (2 threads, 6.0MB, 5 items).
     */
    fun resolvePreloadConfig(tier: MemoryTier): PreloadConfig = when (tier) {
        MemoryTier.LOW -> PreloadConfig.LOW
        MemoryTier.MID -> PreloadConfig.MID
        MemoryTier.HIGH -> PreloadConfig.HIGH
    }

    fun resolvePreloadConfig(snapshot: DeviceMemorySnapshot): PreloadConfig =
        resolvePreloadConfig(resolveTier(snapshot))

    fun resolvePreloadConfig(context: Context): PreloadConfig =
        resolvePreloadConfig(resolveTier(context))

    /**
     * Resolves how many recommendation feed requests may run concurrently when filling a page.
     * Low-RAM devices fetch serially (`1`) to avoid overlapping multi-MB feed payloads in LOS.
     */
    fun resolveRecommendationConcurrency(tier: MemoryTier): Int = when (tier) {
        MemoryTier.LOW -> 1
        MemoryTier.MID -> 2
        MemoryTier.HIGH -> 4
    }

    fun resolveRecommendationConcurrency(context: Context): Int =
        resolveRecommendationConcurrency(resolveTier(context))

    /**
     * Reads memory snapshot from the given [Context] using the configured reader.
     */
    fun readSnapshot(context: Context): DeviceMemorySnapshot {
        return memorySnapshotReader.readSnapshot(context)
    }
}
