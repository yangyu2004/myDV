package com.github.mytv.dv.playback

import android.content.ComponentCallbacks2
import android.content.Context
import com.github.mytv.dv.app.MyDvApplication
import com.github.mytv.dv.feature.player.PlaybackBufferPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class DeviceMemoryIntegrationTest {

    @Before
    fun setUp() {
        DeviceMemoryPolicy.resetReader()
        VideoPreloader.clearRegistry()
    }

    @After
    fun tearDown() {
        DeviceMemoryPolicy.resetReader()
        VideoPreloader.clearRegistry()
    }

    @Test
    fun lowRamProjectorProfileYieldsExpectedComponentParameters() {
        val projectorSnapshot = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = true,
            totalMemBytes = 2L * 1024L * 1024L * 1024L,
            memoryClassMb = 128,
        )
        val tier = DeviceMemoryPolicy.resolveTier(projectorSnapshot)
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, tier)

        // 1. MediaCache Disk Bytes: 256MB
        assertEquals(256L * 1024L * 1024L, DeviceMemoryPolicy.resolveMediaCacheDiskBytes(tier))

        // 2. ExoPlayer TargetBufferBytes: 10MB
        assertEquals(10 * 1024 * 1024, DeviceMemoryPolicy.resolveTargetBufferBytes(tier))

        // 3. ExoPlayer Buffer Durations: 8s ~ 22s
        val (minBufferMs, maxBufferMs) = DeviceMemoryPolicy.resolveBufferDurationsMs(tier)
        assertEquals(8_000, minBufferMs)
        assertEquals(22_000, maxBufferMs)

        // 4. VideoPreloader Config: 1 thread, 3.0MB cap, 2 items window
        val preloadConfig = DeviceMemoryPolicy.resolvePreloadConfig(tier)
        assertEquals(1, preloadConfig.threadCount)
        assertEquals(3L * 1024L * 1024L, preloadConfig.maxPreloadBytes)
        assertEquals(2, preloadConfig.windowSize)
    }

    @Test
    fun midRamBoxProfileYieldsExpectedComponentParameters() {
        val midSnapshot = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = 3L * 1024L * 1024L * 1024L,
            memoryClassMb = 256,
        )
        val tier = DeviceMemoryPolicy.resolveTier(midSnapshot)
        assertEquals(DeviceMemoryPolicy.MemoryTier.MID, tier)

        assertEquals(384L * 1024L * 1024L, DeviceMemoryPolicy.resolveMediaCacheDiskBytes(tier))
        assertEquals(20 * 1024 * 1024, DeviceMemoryPolicy.resolveTargetBufferBytes(tier))
        assertEquals(Pair(12_000, 32_000), DeviceMemoryPolicy.resolveBufferDurationsMs(tier))
        val preloadConfig = DeviceMemoryPolicy.resolvePreloadConfig(tier)
        assertEquals(2, preloadConfig.threadCount)
        assertEquals(4L * 1024L * 1024L, preloadConfig.maxPreloadBytes)
        assertEquals(3, preloadConfig.windowSize)
    }

    @Test
    fun highRamFlagshipProfileYieldsExpectedComponentParameters() {
        val highSnapshot = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = 6L * 1024L * 1024L * 1024L,
            memoryClassMb = 512,
        )
        val tier = DeviceMemoryPolicy.resolveTier(highSnapshot)
        assertEquals(DeviceMemoryPolicy.MemoryTier.HIGH, tier)

        assertEquals(512L * 1024L * 1024L, DeviceMemoryPolicy.resolveMediaCacheDiskBytes(tier))
        assertEquals(32 * 1024 * 1024, DeviceMemoryPolicy.resolveTargetBufferBytes(tier))
        assertEquals(Pair(15_000, 40_000), DeviceMemoryPolicy.resolveBufferDurationsMs(tier))
        val preloadConfig = DeviceMemoryPolicy.resolvePreloadConfig(tier)
        assertEquals(2, preloadConfig.threadCount)
        assertEquals(6L * 1024L * 1024L, preloadConfig.maxPreloadBytes)
        assertEquals(5, preloadConfig.windowSize)
    }

    @Test
    @Suppress("DEPRECATION")
    fun trimMemoryLevelComparisonVerifiesLowMemoryThresholds() {
        // TRIM_MEMORY_RUNNING_LOW is 10
        // Levels >= 10 MUST trigger cache trimming
        assertTrue(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertTrue(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertTrue(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertTrue(ComponentCallbacks2.TRIM_MEMORY_COMPLETE >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)

        // Moderate running (5) must NOT trigger aggressive eviction
        assertFalse(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)

        // Foreground running-low trims memory caches without wiping disk media cache
        assertTrue(MyDvApplication.shouldTrimInMemoryCaches(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertTrue(MyDvApplication.shouldTrimInMemoryCaches(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertTrue(MyDvApplication.shouldTrimInMemoryCaches(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertTrue(MyDvApplication.shouldTrimInMemoryCaches(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
        assertFalse(MyDvApplication.shouldTrimInMemoryCaches(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))

        assertFalse(MyDvApplication.shouldClearDiskMediaCache(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertFalse(MyDvApplication.shouldClearDiskMediaCache(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertFalse(MyDvApplication.shouldClearDiskMediaCache(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertTrue(MyDvApplication.shouldClearDiskMediaCache(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
    }

    @Test
    fun imageCacheBudgetAdaptsAccuratelyToDeviceTiers() {
        DeviceMemoryPolicy.memorySnapshotReader = DeviceMemoryPolicy.MemorySnapshotReader {
            DeviceMemoryPolicy.DeviceMemorySnapshot(
                isLowRamDevice = true,
                totalMemBytes = 2L * 1024L * 1024L * 1024L,
                memoryClassMb = 128,
            )
        }
        val dummyContext = createDummyContext()
        val lowBudget = MyDvApplication.ImageCacheBudget.resolve(dummyContext)
        assertEquals(0.10, lowBudget.memoryPercent, 0.001)
        assertEquals(64L * 1024L * 1024L, lowBudget.diskBytes)

        DeviceMemoryPolicy.memorySnapshotReader = DeviceMemoryPolicy.MemorySnapshotReader {
            DeviceMemoryPolicy.DeviceMemorySnapshot(
                isLowRamDevice = false,
                totalMemBytes = 3L * 1024L * 1024L * 1024L,
                memoryClassMb = 192,
            )
        }
        val midBudget = MyDvApplication.ImageCacheBudget.resolve(dummyContext)
        assertEquals(0.15, midBudget.memoryPercent, 0.001)
        assertEquals(96L * 1024L * 1024L, midBudget.diskBytes)

        DeviceMemoryPolicy.memorySnapshotReader = DeviceMemoryPolicy.MemorySnapshotReader {
            DeviceMemoryPolicy.DeviceMemorySnapshot(
                isLowRamDevice = false,
                totalMemBytes = 6L * 1024L * 1024L * 1024L,
                memoryClassMb = 512,
            )
        }
        val highBudget = MyDvApplication.ImageCacheBudget.resolve(dummyContext)
        assertEquals(0.25, highBudget.memoryPercent, 0.001)
        assertEquals(128L * 1024L * 1024L, highBudget.diskBytes)
    }

    @Test
    fun playbackBufferPolicyDelegatesToDeviceMemoryPolicy() {
        DeviceMemoryPolicy.memorySnapshotReader = DeviceMemoryPolicy.MemorySnapshotReader {
            DeviceMemoryPolicy.DeviceMemorySnapshot(
                isLowRamDevice = true,
                totalMemBytes = 2L * 1024L * 1024L * 1024L,
                memoryClassMb = 128,
            )
        }
        val dummyContext = createDummyContext()
        assertEquals(10 * 1024 * 1024, PlaybackBufferPolicy.targetBufferBytes(dummyContext))

        DeviceMemoryPolicy.memorySnapshotReader = DeviceMemoryPolicy.MemorySnapshotReader {
            DeviceMemoryPolicy.DeviceMemorySnapshot(
                isLowRamDevice = false,
                totalMemBytes = 3L * 1024L * 1024L * 1024L,
                memoryClassMb = 256,
            )
        }
        assertEquals(20 * 1024 * 1024, PlaybackBufferPolicy.targetBufferBytes(dummyContext))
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
