package com.github.mytv.dv.playback

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * Unit tests verifying tier resolution, caching allocations, buffer durations,
 * and preloading concurrency across Low-RAM, Mid-RAM, and High-RAM hardware tiers.
 */
class DeviceMemoryPolicyTest {

    @Before
    fun setUp() {
        DeviceMemoryPolicy.resetReader()
    }

    @After
    fun tearDown() {
        DeviceMemoryPolicy.resetReader()
    }

    // ------------------------------------------------------------------------
    // Tier 1: Low-RAM Tier (Target Projector: Coocaa 3H352_C10 / Hi3751V350)
    // ------------------------------------------------------------------------

    @Test
    fun targetProjectorMatchesLowTierAndResolvesConservativeBudgets() {
        // Coocaa 3H352_C10 hardware profile:
        // isLowRamDevice=true, totalMem=2GB, heapgrowthlimit=128m
        val projectorSnapshot = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = true,
            totalMemBytes = 2L * 1024L * 1024L * 1024L,
            memoryClassMb = 128,
        )

        val tier = DeviceMemoryPolicy.resolveTier(projectorSnapshot)
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, tier)

        val diskBytes = DeviceMemoryPolicy.resolveMediaCacheDiskBytes(projectorSnapshot)
        assertEquals(256L * 1024L * 1024L, diskBytes) // 256 MB

        val targetBufferBytes = DeviceMemoryPolicy.resolveTargetBufferBytes(projectorSnapshot)
        assertEquals(10 * 1024 * 1024, targetBufferBytes) // 10 MB

        val (minBufferMs, maxBufferMs) = DeviceMemoryPolicy.resolveBufferDurationsMs(projectorSnapshot)
        assertEquals(8_000, minBufferMs)
        assertEquals(22_000, maxBufferMs)

        assertEquals(0 to 1, DeviceMemoryPolicy.resolvePlaylistWindowBounds(tier))
        assertEquals(1, DeviceMemoryPolicy.resolveCoverPrewarmCount(tier))
        assertEquals(640 to 360, DeviceMemoryPolicy.resolveCoverTargetSizePx(tier))

        val preloadConfig = DeviceMemoryPolicy.resolvePreloadConfig(projectorSnapshot)
        assertEquals(1, preloadConfig.threadCount)
        assertEquals(3L * 1024L * 1024L, preloadConfig.maxPreloadBytes) // 3.0 MB
        assertEquals(2, preloadConfig.windowSize)

        val sourcePreload = DeviceMemoryPolicy.resolveSourcePreloadPolicy(projectorSnapshot)
        assertEquals(1, sourcePreload.maxAheadItems)
        assertEquals(1_500L, sourcePreload.primaryDurationMs)
        assertEquals(0L, sourcePreload.secondaryDurationMs)

        assertEquals(1, DeviceMemoryPolicy.resolveRecommendationConcurrency(tier))
    }

    @Test
    fun lowRamFlagAloneForcesLowTierEvenWithHigherMemory() {
        val snapshot = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = true,
            totalMemBytes = 3L * 1024L * 1024L * 1024L,
            memoryClassMb = 256,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, DeviceMemoryPolicy.resolveTier(snapshot))
        assertEquals(256L * 1024L * 1024L, DeviceMemoryPolicy.resolveMediaCacheDiskBytes(snapshot))
        assertEquals(10 * 1024 * 1024, DeviceMemoryPolicy.resolveTargetBufferBytes(snapshot))
    }

    @Test
    fun totalMemoryBelowOrEqual2GbForcesLowTier() {
        // Real-world 2GB device reporting ~1.85GB totalMem due to kernel/GPU reservations
        val snapshot = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = 1_950_000_000L,
            memoryClassMb = 192,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, DeviceMemoryPolicy.resolveTier(snapshot))
        assertEquals(DeviceMemoryPolicy.PreloadConfig.LOW, DeviceMemoryPolicy.resolvePreloadConfig(snapshot))
    }

    @Test
    fun memoryClassBelowOrEqual128ForcesLowTier() {
        val snapshot = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = 3L * 1024L * 1024L * 1024L,
            memoryClassMb = 128,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, DeviceMemoryPolicy.resolveTier(snapshot))
        assertEquals(Pair(8_000, 22_000), DeviceMemoryPolicy.resolveBufferDurationsMs(snapshot))
    }

    // ------------------------------------------------------------------------
    // Tier 2: Mid-RAM Tier (Typical 3GB / 4GB TV Boxes)
    // ------------------------------------------------------------------------

    @Test
    fun typical3GbTvBoxResolvesMidTier() {
        val snapshot = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = 3L * 1024L * 1024L * 1024L,
            memoryClassMb = 192,
        )

        val tier = DeviceMemoryPolicy.resolveTier(snapshot)
        assertEquals(DeviceMemoryPolicy.MemoryTier.MID, tier)

        val diskBytes = DeviceMemoryPolicy.resolveMediaCacheDiskBytes(snapshot)
        assertEquals(384L * 1024L * 1024L, diskBytes) // 384 MB

        val targetBufferBytes = DeviceMemoryPolicy.resolveTargetBufferBytes(snapshot)
        assertEquals(20 * 1024 * 1024, targetBufferBytes) // 20 MB

        val (minBufferMs, maxBufferMs) = DeviceMemoryPolicy.resolveBufferDurationsMs(snapshot)
        assertEquals(12_000, minBufferMs)
        assertEquals(32_000, maxBufferMs)

        assertEquals(1 to 2, DeviceMemoryPolicy.resolvePlaylistWindowBounds(tier))
        assertEquals(2, DeviceMemoryPolicy.resolveCoverPrewarmCount(tier))
        assertEquals(800 to 450, DeviceMemoryPolicy.resolveCoverTargetSizePx(tier))

        val preloadConfig = DeviceMemoryPolicy.resolvePreloadConfig(snapshot)
        assertEquals(2, preloadConfig.threadCount)
        assertEquals(4L * 1024L * 1024L, preloadConfig.maxPreloadBytes) // 4.0 MB
        assertEquals(3, preloadConfig.windowSize)

        val sourcePreload = DeviceMemoryPolicy.resolveSourcePreloadPolicy(snapshot)
        assertEquals(2, sourcePreload.maxAheadItems)
        assertEquals(2_000L, sourcePreload.primaryDurationMs)
        assertEquals(0L, sourcePreload.secondaryDurationMs)

        assertEquals(2, DeviceMemoryPolicy.resolveRecommendationConcurrency(tier))
    }

    @Test
    fun exact4GbAnd256MbBoundaryResolvesMidTier() {
        val snapshot = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = 4L * 1024L * 1024L * 1024L,
            memoryClassMb = 256,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.MID, DeviceMemoryPolicy.resolveTier(snapshot))
        assertEquals(384L * 1024L * 1024L, DeviceMemoryPolicy.resolveMediaCacheDiskBytes(snapshot))
        assertEquals(20 * 1024 * 1024, DeviceMemoryPolicy.resolveTargetBufferBytes(snapshot))
    }

    @Test
    fun asymmetricHighMemLowHeapDeviceFallsBackToMidTier() {
        // 6GB RAM device but vendor-limited heap (memoryClass=256) cannot afford High allocations
        val snapshot = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = 6L * 1024L * 1024L * 1024L,
            memoryClassMb = 256,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.MID, DeviceMemoryPolicy.resolveTier(snapshot))
    }

    @Test
    fun asymmetricLowMemHighHeapDeviceFallsBackToMidTier() {
        // 3GB RAM device but high memoryClass (512) cannot afford High allocations due to physical RAM cap
        val snapshot = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = 3L * 1024L * 1024L * 1024L,
            memoryClassMb = 512,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.MID, DeviceMemoryPolicy.resolveTier(snapshot))
    }

    // ------------------------------------------------------------------------
    // Tier 3: High-RAM Tier (> 4GB RAM AND memoryClass > 256MB)
    // ------------------------------------------------------------------------

    @Test
    fun flagshipBoxResolvesHighTierAndMaxBudgets() {
        val snapshot = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = 6L * 1024L * 1024L * 1024L,
            memoryClassMb = 512,
        )

        val tier = DeviceMemoryPolicy.resolveTier(snapshot)
        assertEquals(DeviceMemoryPolicy.MemoryTier.HIGH, tier)

        val diskBytes = DeviceMemoryPolicy.resolveMediaCacheDiskBytes(snapshot)
        assertEquals(512L * 1024L * 1024L, diskBytes) // 512 MB

        val targetBufferBytes = DeviceMemoryPolicy.resolveTargetBufferBytes(snapshot)
        assertEquals(32 * 1024 * 1024, targetBufferBytes) // 32 MB

        val (minBufferMs, maxBufferMs) = DeviceMemoryPolicy.resolveBufferDurationsMs(snapshot)
        assertEquals(15_000, minBufferMs)
        assertEquals(40_000, maxBufferMs)

        assertEquals(1 to 2, DeviceMemoryPolicy.resolvePlaylistWindowBounds(tier))
        assertEquals(3, DeviceMemoryPolicy.resolveCoverPrewarmCount(tier))
        assertEquals(960 to 540, DeviceMemoryPolicy.resolveCoverTargetSizePx(tier))

        val preloadConfig = DeviceMemoryPolicy.resolvePreloadConfig(snapshot)
        assertEquals(2, preloadConfig.threadCount)
        assertEquals(6L * 1024L * 1024L, preloadConfig.maxPreloadBytes) // 6.0 MB
        assertEquals(5, preloadConfig.windowSize)

        val sourcePreload = DeviceMemoryPolicy.resolveSourcePreloadPolicy(snapshot)
        assertEquals(2, sourcePreload.maxAheadItems)
        assertEquals(2_500L, sourcePreload.primaryDurationMs)
        assertEquals(1_000L, sourcePreload.secondaryDurationMs)

        assertEquals(4, DeviceMemoryPolicy.resolveRecommendationConcurrency(tier))
    }

    // ------------------------------------------------------------------------
    // Context Injection & Shadow/Mock Reader Verification
    // ------------------------------------------------------------------------

    @Test
    fun customSnapshotReaderSimulatesActivityManagerAcrossTiers() {
        // Inject a reader simulating low-RAM device
        DeviceMemoryPolicy.memorySnapshotReader = DeviceMemoryPolicy.MemorySnapshotReader {
            DeviceMemoryPolicy.DeviceMemorySnapshot(
                isLowRamDevice = true,
                totalMemBytes = 2L * 1024L * 1024L * 1024L,
                memoryClassMb = 128,
            )
        }

        // Test context-based resolution with a dummy stub
        val stubContext = createDummyContext()
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, DeviceMemoryPolicy.resolveTier(stubContext))
        assertEquals(256L * 1024L * 1024L, DeviceMemoryPolicy.resolveMediaCacheDiskBytes(stubContext))
        assertEquals(10 * 1024 * 1024, DeviceMemoryPolicy.resolveTargetBufferBytes(stubContext))
        assertEquals(Pair(8_000, 22_000), DeviceMemoryPolicy.resolveBufferDurationsMs(stubContext))
        assertEquals(DeviceMemoryPolicy.PreloadConfig.LOW, DeviceMemoryPolicy.resolvePreloadConfig(stubContext))

        // Reconfigure reader for high-RAM tier
        DeviceMemoryPolicy.memorySnapshotReader = DeviceMemoryPolicy.MemorySnapshotReader {
            DeviceMemoryPolicy.DeviceMemorySnapshot(
                isLowRamDevice = false,
                totalMemBytes = 8L * 1024L * 1024L * 1024L,
                memoryClassMb = 512,
            )
        }

        assertEquals(DeviceMemoryPolicy.MemoryTier.HIGH, DeviceMemoryPolicy.resolveTier(stubContext))
        assertEquals(512L * 1024L * 1024L, DeviceMemoryPolicy.resolveMediaCacheDiskBytes(stubContext))
        assertEquals(32 * 1024 * 1024, DeviceMemoryPolicy.resolveTargetBufferBytes(stubContext))
        assertEquals(Pair(15_000, 40_000), DeviceMemoryPolicy.resolveBufferDurationsMs(stubContext))
        assertEquals(DeviceMemoryPolicy.PreloadConfig.HIGH, DeviceMemoryPolicy.resolvePreloadConfig(stubContext))
    }

    @Test
    fun buildTimeMemoryAndImageCacheOverridesTakePrecedenceOverTierWhenPositive() {
        DeviceMemoryPolicy.memorySnapshotReader = DeviceMemoryPolicy.MemorySnapshotReader {
            DeviceMemoryPolicy.DeviceMemorySnapshot(
                isLowRamDevice = true,
                totalMemBytes = 2L * 1024L * 1024L * 1024L,
                memoryClassMb = 128,
            )
        }
        val stubContext = createDummyContext()
        try {
            DeviceMemoryPolicy.diskCacheOverrideMb = 768
            DeviceMemoryPolicy.targetBufferOverrideMb = 24
            assertEquals(768L * 1024L * 1024L, DeviceMemoryPolicy.resolveMediaCacheDiskBytes(stubContext))
            assertEquals(24 * 1024 * 1024, DeviceMemoryPolicy.resolveTargetBufferBytes(stubContext))

            val customImageBudget = com.github.mytv.dv.app.MyDvApplication.ImageCacheBudget.resolve(
                context = stubContext,
                diskOverrideMb = 160,
            )
            assertEquals(160L * 1024L * 1024L, customImageBudget.diskBytes)
        } finally {
            DeviceMemoryPolicy.resetReader()
        }
        assertEquals(256L * 1024L * 1024L, DeviceMemoryPolicy.resolveMediaCacheDiskBytes(stubContext))
        assertEquals(10 * 1024 * 1024, DeviceMemoryPolicy.resolveTargetBufferBytes(stubContext))
    }

    private fun createDummyContext(): Context {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe")
        field.isAccessible = true
        val unsafe = field.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateInstance.invoke(unsafe, android.content.ContextWrapper::class.java) as Context
    }
}
