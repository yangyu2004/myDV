package com.github.mytv.dv.playback

import android.app.ActivityManager
import android.content.Context
import androidx.annotation.VisibleForTesting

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
     * Configuration for video preloader concurrency and window capacity.
     */
    data class PreloadConfig(
        val threadCount: Int,
        val maxPreloadBytes: Long,
        val windowSize: Int,
    ) {
        companion object {
            val LOW = PreloadConfig(threadCount = 1, maxPreloadBytes = 1L * 1024L * 1024L, windowSize = 2)
            val MID = PreloadConfig(threadCount = 2, maxPreloadBytes = 2L * 1024L * 1024L, windowSize = 3)
            val HIGH = PreloadConfig(threadCount = 2, maxPreloadBytes = 3L * 1024L * 1024L, windowSize = 5)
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

    // MediaCache Disk Limits
    const val DISK_CACHE_LOW_BYTES = 64L * 1024L * 1024L    // 64 MB
    const val DISK_CACHE_MID_BYTES = 128L * 1024L * 1024L   // 128 MB
    const val DISK_CACHE_HIGH_BYTES = 256L * 1024L * 1024L  // 256 MB

    // Player Memory Buffer Caps (LoadControl targetBufferBytes)
    const val TARGET_BUFFER_LOW_BYTES = 8 * 1024 * 1024     // 8 MB
    const val TARGET_BUFFER_MID_BYTES = 24 * 1024 * 1024    // 24 MB
    const val TARGET_BUFFER_HIGH_BYTES = 32 * 1024 * 1024   // 32 MB

    // Player Buffer Durations (minBufferMs, maxBufferMs)
    val BUFFER_DURATIONS_LOW_MS = Pair(4_000, 12_000)
    val BUFFER_DURATIONS_MID_MS = Pair(6_000, 20_000)
    val BUFFER_DURATIONS_HIGH_MS = Pair(8_000, 24_000)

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

    @VisibleForTesting
    internal fun resetReader() {
        memorySnapshotReader = defaultReader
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
     * Low-RAM: 64MB, Mid-RAM: 128MB, High-RAM: 256MB.
     */
    fun resolveMediaCacheDiskBytes(tier: MemoryTier): Long = when (tier) {
        MemoryTier.LOW -> DISK_CACHE_LOW_BYTES
        MemoryTier.MID -> DISK_CACHE_MID_BYTES
        MemoryTier.HIGH -> DISK_CACHE_HIGH_BYTES
    }

    fun resolveMediaCacheDiskBytes(snapshot: DeviceMemorySnapshot): Long =
        resolveMediaCacheDiskBytes(resolveTier(snapshot))

    fun resolveMediaCacheDiskBytes(context: Context): Long =
        resolveMediaCacheDiskBytes(resolveTier(context))

    /**
     * Resolves the player memory buffer limit in bytes for ExoPlayer LoadControl.
     * Low-RAM: 8MB, Mid-RAM: 24MB, High-RAM: 32MB.
     */
    fun resolveTargetBufferBytes(tier: MemoryTier): Int = when (tier) {
        MemoryTier.LOW -> TARGET_BUFFER_LOW_BYTES
        MemoryTier.MID -> TARGET_BUFFER_MID_BYTES
        MemoryTier.HIGH -> TARGET_BUFFER_HIGH_BYTES
    }

    fun resolveTargetBufferBytes(snapshot: DeviceMemorySnapshot): Int =
        resolveTargetBufferBytes(resolveTier(snapshot))

    fun resolveTargetBufferBytes(context: Context): Int =
        resolveTargetBufferBytes(resolveTier(context))

    /**
     * Resolves the playback buffer duration window (minBufferMs to maxBufferMs).
     * Low-RAM: (4_000ms, 12_000ms), Mid-RAM: (6_000ms, 20_000ms), High-RAM: (8_000ms, 24_000ms).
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
     * Resolves the preload policy configuration (threadCount, maxPreloadBytes, windowSize).
     * Low-RAM: (1 thread, 1.0MB, 2 items), Mid-RAM: (2 threads, 2.0MB, 3 items), High-RAM: (2 threads, 3.0MB, 5 items).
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
     * Reads memory snapshot from the given [Context] using the configured reader.
     */
    fun readSnapshot(context: Context): DeviceMemorySnapshot {
        return memorySnapshotReader.readSnapshot(context)
    }
}
