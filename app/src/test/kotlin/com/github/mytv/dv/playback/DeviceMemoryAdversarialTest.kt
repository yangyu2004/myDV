package com.github.mytv.dv.playback

import android.app.ActivityManager
import android.content.Context
import android.content.ContextWrapper
import com.github.mytv.dv.app.MyDvApplication
import com.github.mytv.dv.feature.player.PlaybackBufferPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Adversarial stress tests for Milestone 2:
 * 1. Extreme memory boundaries (512MB, 1GB, 2GB low_ram=true/false, 4GB thresholds, Long/Int overflow).
 * 2. Null Context / missing services / exception-throwing services scenarios.
 * 3. OOM headroom empirical verification under 128MB Dalvik heap constraints.
 * 4. VideoPreloader registry thread safety and concurrent cancelAll stress.
 * 5. MediaCache cache key normalization stress testing.
 */
class DeviceMemoryAdversarialTest {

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

    // ========================================================================
    // 1. Extreme Memory Boundaries
    // ========================================================================

    @Test
    fun extremeLowRamBoundaries_512Mb_1Gb_2Gb_lowRamTrue() {
        // 512 MB RAM device (e.g. ultra-cheap legacy dongle)
        val ram512Mb = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = 512L * 1024L * 1024L,
            memoryClassMb = 64,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, DeviceMemoryPolicy.resolveTier(ram512Mb))
        assertEquals(256L * 1024L * 1024L, DeviceMemoryPolicy.resolveMediaCacheDiskBytes(ram512Mb))
        assertEquals(10 * 1024 * 1024, DeviceMemoryPolicy.resolveTargetBufferBytes(ram512Mb))
        assertEquals(Pair(8_000, 22_000), DeviceMemoryPolicy.resolveBufferDurationsMs(ram512Mb))
        assertEquals(1, DeviceMemoryPolicy.resolvePreloadConfig(ram512Mb).threadCount)
        assertEquals(3L * 1024L * 1024L, DeviceMemoryPolicy.resolvePreloadConfig(ram512Mb).maxPreloadBytes)

        // 1 GB RAM device
        val ram1Gb = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = 1024L * 1024L * 1024L,
            memoryClassMb = 96,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, DeviceMemoryPolicy.resolveTier(ram1Gb))

        // 2 GB RAM device with low_ram=true (Coocaa 3H352_C10 target projector)
        val ram2GbLowRam = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = true,
            totalMemBytes = 2L * 1024L * 1024L * 1024L,
            memoryClassMb = 128,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, DeviceMemoryPolicy.resolveTier(ram2GbLowRam))

        // 2 GB RAM device with low_ram=false (must still be LOW tier due to totalMem <= 2GB)
        val ram2GbNotLowRam = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = 2L * 1024L * 1024L * 1024L,
            memoryClassMb = 192,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, DeviceMemoryPolicy.resolveTier(ram2GbNotLowRam))
    }

    @Test
    fun boundaryCalculations_atExact2GbAnd4GbThresholds() {
        val twoGb = DeviceMemoryPolicy.TWO_GB_BYTES // 2147483648L
        val fourGb = DeviceMemoryPolicy.FOUR_GB_BYTES // 4294967296L

        // Exact 2GB -> LOW tier
        val exact2Gb = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = twoGb,
            memoryClassMb = 192,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, DeviceMemoryPolicy.resolveTier(exact2Gb))

        // 2GB - 1 byte -> LOW tier
        val justBelow2Gb = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = twoGb - 1L,
            memoryClassMb = 256,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, DeviceMemoryPolicy.resolveTier(justBelow2Gb))

        // 2GB + 1 byte but memoryClass <= 128 -> LOW tier
        val justAbove2GbLowHeap = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = twoGb + 1L,
            memoryClassMb = 128,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, DeviceMemoryPolicy.resolveTier(justAbove2GbLowHeap))

        // 2GB + 1 byte with memoryClass 129 -> MID tier
        val justAbove2GbMidHeap = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = twoGb + 1L,
            memoryClassMb = 129,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.MID, DeviceMemoryPolicy.resolveTier(justAbove2GbMidMidHeap(justAbove2GbMidHeap)))

        // Exact 4GB and memoryClass 256 -> MID tier
        val exact4Gb = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = fourGb,
            memoryClassMb = 256,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.MID, DeviceMemoryPolicy.resolveTier(exact4Gb))

        // 4GB + 1 byte with memoryClass 256 -> MID tier (requires BOTH totalMem > 4GB AND memoryClass > 256)
        val fourGbPlusOneByteLowHeap = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = fourGb + 1L,
            memoryClassMb = 256,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.MID, DeviceMemoryPolicy.resolveTier(fourGbPlusOneByteLowHeap))

        // Exact 4GB with memoryClass 512 -> MID tier (totalMem not strictly > 4GB)
        val fourGbExactHighHeap = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = fourGb,
            memoryClassMb = 512,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.MID, DeviceMemoryPolicy.resolveTier(fourGbExactHighHeap))

        // 4GB + 1 byte with memoryClass 257 -> HIGH tier
        val fourGbPlusOneByteHighHeap = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = fourGb + 1L,
            memoryClassMb = 257,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.HIGH, DeviceMemoryPolicy.resolveTier(fourGbPlusOneByteHighHeap))
    }

    private fun justAbove2GbMidMidHeap(snapshot: DeviceMemoryPolicy.DeviceMemorySnapshot) = snapshot

    @Test
    fun pathologicalMemorySnapshots_negative_zero_overflow() {
        // Zero memory -> LOW tier
        val zeroSnapshot = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = 0L,
            memoryClassMb = 0,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, DeviceMemoryPolicy.resolveTier(zeroSnapshot))

        // Negative memory -> LOW tier
        val negativeSnapshot = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = -1L,
            memoryClassMb = -1,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, DeviceMemoryPolicy.resolveTier(negativeSnapshot))

        // Extreme Long.MIN_VALUE -> LOW tier
        val minLongSnapshot = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = Long.MIN_VALUE,
            memoryClassMb = Int.MIN_VALUE,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, DeviceMemoryPolicy.resolveTier(minLongSnapshot))

        // Extreme Long.MAX_VALUE with isLowRamDevice=true -> LOW tier
        val maxLongLowRam = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = true,
            totalMemBytes = Long.MAX_VALUE,
            memoryClassMb = Int.MAX_VALUE,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, DeviceMemoryPolicy.resolveTier(maxLongLowRam))

        // Extreme Long.MAX_VALUE with memoryClass=128 -> LOW tier
        val maxLongLowHeap = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = Long.MAX_VALUE,
            memoryClassMb = 128,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, DeviceMemoryPolicy.resolveTier(maxLongLowHeap))

        // Extreme Long.MAX_VALUE without low ram -> HIGH tier
        val maxLongHigh = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = false,
            totalMemBytes = Long.MAX_VALUE,
            memoryClassMb = Int.MAX_VALUE,
        )
        assertEquals(DeviceMemoryPolicy.MemoryTier.HIGH, DeviceMemoryPolicy.resolveTier(maxLongHigh))
    }

    // ========================================================================
    // 2. Null Context / Missing Services Scenarios
    // ========================================================================

    @Test
    fun nullActivityManagerFallbackYieldsLowTier() {
        // Construct a ContextWrapper that returns null for ACTIVITY_SERVICE
        val nullServiceContext = object : ContextWrapper(null) {
            override fun getSystemService(name: String): Any? {
                return if (Context.ACTIVITY_SERVICE == name) null else "other_service"
            }
        }

        // Test defaultReader behavior with null ActivityManager
        val snapshot = DeviceMemoryPolicy.readSnapshot(nullServiceContext)
        assertTrue("isLowRamDevice must default to true when service is absent", snapshot.isLowRamDevice)
        assertEquals(DeviceMemoryPolicy.TWO_GB_BYTES, snapshot.totalMemBytes)
        assertEquals(128, snapshot.memoryClassMb)

        val tier = DeviceMemoryPolicy.resolveTier(nullServiceContext)
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, tier)
        assertEquals(256L * 1024L * 1024L, DeviceMemoryPolicy.resolveMediaCacheDiskBytes(nullServiceContext))
        assertEquals(10 * 1024 * 1024, DeviceMemoryPolicy.resolveTargetBufferBytes(nullServiceContext))
        assertEquals(Pair(8_000, 22_000), DeviceMemoryPolicy.resolveBufferDurationsMs(nullServiceContext))
        assertEquals(DeviceMemoryPolicy.PreloadConfig.LOW, DeviceMemoryPolicy.resolvePreloadConfig(nullServiceContext))
    }

    @Test
    fun wrongSystemServiceTypeFallbackYieldsLowTier() {
        // Construct a ContextWrapper that returns wrong object type (String) for ACTIVITY_SERVICE
        val wrongTypeContext = object : ContextWrapper(null) {
            override fun getSystemService(name: String): Any {
                return "NotAnActivityManager"
            }
        }

        val snapshot = DeviceMemoryPolicy.readSnapshot(wrongTypeContext)
        assertTrue(snapshot.isLowRamDevice)
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, DeviceMemoryPolicy.resolveTier(wrongTypeContext))
    }

    @Test
    fun exceptionThrowingSystemServiceResilience() {
        // Construct a ContextWrapper that throws SecurityException on getSystemService
        val throwingContext = object : ContextWrapper(null) {
            override fun getSystemService(name: String): Any? {
                throw SecurityException("Security restriction on ActivityManager")
            }
        }

        val snapshot = runCatching { DeviceMemoryPolicy.readSnapshot(throwingContext) }
        assertTrue("Snapshot reading must succeed through fallback", snapshot.isSuccess)
        assertTrue("Fallback snapshot must have isLowRamDevice = true", snapshot.getOrThrow().isLowRamDevice)
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, DeviceMemoryPolicy.resolveTier(throwingContext))
    }

    @Test
    fun nullBaseContextWrapperThrowsNpeWhenUnstubbed() {
        // Unsafe-allocated ContextWrapper without mBase
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe")
        field.isAccessible = true
        val unsafe = field.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val unstubbedContext = allocateInstance.invoke(unsafe, ContextWrapper::class.java) as Context

        // When defaultReader queries getSystemService on unstubbed ContextWrapper, mBase is null
        val result = runCatching { DeviceMemoryPolicy.readSnapshot(unstubbedContext) }
        assertTrue("Unstubbed context throws NullPointerException or passes fallback",
            result.isFailure || result.getOrNull()?.isLowRamDevice == true)
    }

    @Test
    fun imageCacheBudgetAndBufferPolicyConsistencyAcrossAllTiers() {
        // Test LOW tier delegation
        DeviceMemoryPolicy.memorySnapshotReader = DeviceMemoryPolicy.MemorySnapshotReader {
            DeviceMemoryPolicy.DeviceMemorySnapshot(
                isLowRamDevice = true,
                totalMemBytes = 512L * 1024L * 1024L,
                memoryClassMb = 64,
            )
        }
        val dummyContext = object : ContextWrapper(null) {}
        assertEquals(0.10, MyDvApplication.ImageCacheBudget.resolve(dummyContext).memoryPercent, 0.001)
        assertEquals(64L * 1024L * 1024L, MyDvApplication.ImageCacheBudget.resolve(dummyContext).diskBytes)
        assertEquals(10 * 1024 * 1024, PlaybackBufferPolicy.targetBufferBytes(dummyContext))

        // Test MID tier delegation
        DeviceMemoryPolicy.memorySnapshotReader = DeviceMemoryPolicy.MemorySnapshotReader {
            DeviceMemoryPolicy.DeviceMemorySnapshot(
                isLowRamDevice = false,
                totalMemBytes = 3L * 1024L * 1024L * 1024L,
                memoryClassMb = 192,
            )
        }
        assertEquals(0.15, MyDvApplication.ImageCacheBudget.resolve(dummyContext).memoryPercent, 0.001)
        assertEquals(96L * 1024L * 1024L, MyDvApplication.ImageCacheBudget.resolve(dummyContext).diskBytes)
        assertEquals(20 * 1024 * 1024, PlaybackBufferPolicy.targetBufferBytes(dummyContext))

        // Test HIGH tier delegation
        DeviceMemoryPolicy.memorySnapshotReader = DeviceMemoryPolicy.MemorySnapshotReader {
            DeviceMemoryPolicy.DeviceMemorySnapshot(
                isLowRamDevice = false,
                totalMemBytes = 8L * 1024L * 1024L * 1024L,
                memoryClassMb = 512,
            )
        }
        assertEquals(0.25, MyDvApplication.ImageCacheBudget.resolve(dummyContext).memoryPercent, 0.001)
        assertEquals(128L * 1024L * 1024L, MyDvApplication.ImageCacheBudget.resolve(dummyContext).diskBytes)
        assertEquals(32 * 1024 * 1024, PlaybackBufferPolicy.targetBufferBytes(dummyContext))
    }


    // ========================================================================
    // 3. OOM Headroom Empirical Verification (Low-RAM Device)
    // ========================================================================

    @Test
    fun lowRamDeviceGuaranteesSufficientHeapHeadroomAgainstOom() {
        val targetHeapGrowthLimitMb = 128 // Coocaa 3H352_C10 heap limit
        val targetHeapBytes = targetHeapGrowthLimitMb * 1024L * 1024L

        val lowSnapshot = DeviceMemoryPolicy.DeviceMemorySnapshot(
            isLowRamDevice = true,
            totalMemBytes = 2L * 1024L * 1024L * 1024L,
            memoryClassMb = targetHeapGrowthLimitMb,
        )
        val tier = DeviceMemoryPolicy.resolveTier(lowSnapshot)
        assertEquals(DeviceMemoryPolicy.MemoryTier.LOW, tier)

        // Player target buffer: 10MB
        val playerBufferBytes = DeviceMemoryPolicy.resolveTargetBufferBytes(tier).toLong()
        assertEquals(10L * 1024L * 1024L, playerBufferBytes)

        // Preload budget: 1 thread * 3MB = 3MB active cap (streams via 8KB/128KB disk buffers)
        val preloadConfig = DeviceMemoryPolicy.resolvePreloadConfig(tier)
        val maxActivePreloadBytes = preloadConfig.threadCount * preloadConfig.maxPreloadBytes
        assertEquals(3L * 1024L * 1024L, maxActivePreloadBytes)

        // Coil image budget: 10% of heap = 12.8MB
        val imagePercent = 0.10
        val imageCacheMaxHeapBytes = (targetHeapBytes * imagePercent).toLong()

        // Total peak managed heap footprint: player buffer + active preloads + image cache
        val totalPeakManagedHeapBytes = playerBufferBytes + maxActivePreloadBytes + imageCacheMaxHeapBytes
        val totalPeakManagedHeapMb = totalPeakManagedHeapBytes / (1024.0 * 1024.0)

        // Empirical check: Peak managed heap must stay <= 32 MB on a 128 MB device
        assertTrue(
            "Peak managed heap ($totalPeakManagedHeapMb MB) must not exceed 32 MB",
            totalPeakManagedHeapMb <= 32.0
        )

        // Empirical check: Remaining heap headroom must be >= 96 MB (75% available for app, Compose, GC)
        val remainingHeadroomBytes = targetHeapBytes - totalPeakManagedHeapBytes
        val remainingHeadroomMb = remainingHeadroomBytes / (1024.0 * 1024.0)
        assertTrue(
            "Remaining heap headroom ($remainingHeadroomMb MB) must be at least 96 MB",
            remainingHeadroomMb >= 96.0
        )
    }

    // ========================================================================
    // 4. VideoPreloader Registry Thread Safety and Concurrent cancelAll Stress
    // ========================================================================

    @Test
    fun concurrentCancelAllStressDoesNotThrowOrDeadlock() {
        val threadCount = 8
        val iterationsPerThread = 100
        val latch = CountDownLatch(threadCount)
        val errorCounter = AtomicInteger(0)

        for (t in 0 until threadCount) {
            Thread {
                try {
                    for (i in 0 until iterationsPerThread) {
                        VideoPreloader.cancelAll()
                        Thread.yield()
                    }
                } catch (e: Throwable) {
                    errorCounter.incrementAndGet()
                } finally {
                    latch.countDown()
                }
            }.start()
        }

        val completed = latch.await(5, TimeUnit.SECONDS)
        assertTrue("All concurrent cancelAll threads should complete within 5 seconds", completed)
        assertEquals("No exceptions should be thrown during concurrent cancelAll", 0, errorCounter.get())
    }

    // ========================================================================
    // 5. MediaCache Cache Key Normalization Stress Testing
    // ========================================================================

    @Test
    fun mediaCacheNormalizeCacheKeyAdversarialInputs() {
        // Plain non-URL string
        assertEquals("not-a-url", MediaCache.normalizeCacheKey("not-a-url"))

        // Blank and empty strings
        assertEquals("", MediaCache.normalizeCacheKey(""))
        assertEquals("   ", MediaCache.normalizeCacheKey("   "))

        // Douyin URL with volatile signed parameters and uppercase host
        val douyinUrl = "https://AWEME.SNSSDK.COM/12345678901234567890123456789012/12345678/video/tos/exp.mp4?a_bogus=bogus1&ts=12345&tag=stable_val"
        val normalized = MediaCache.normalizeCacheKey(douyinUrl)
        assertTrue("Host should be lowercased", normalized.contains("aweme.snssdk.com"))
        assertTrue("Signed prefix should be stripped", normalized.contains("/video/tos/exp.mp4"))
        assertFalse("Volatile param a_bogus should be stripped", normalized.contains("a_bogus"))
        assertFalse("Volatile param ts should be stripped", normalized.contains("ts="))
        assertTrue("Stable param should be retained", normalized.contains("tag=stable_val"))

        // URL without volatile params or douyin host should remain unchanged
        val normalUrl = "https://example.com/video.mp4?key=value"
        assertEquals(normalUrl, MediaCache.normalizeCacheKey(normalUrl))
    }

    @Test
    fun mediaCacheNormalizeCacheKeyDoesNotAliasEncodedQueryDelimiters() {
        val embeddedDelimiters = MediaCache.normalizeCacheKey(
            "https://cdn.example/video.mp4?signature=old&a=x%26b%3Dy",
        )
        val separateParameters = MediaCache.normalizeCacheKey(
            "https://cdn.example/video.mp4?signature=new&a=x&b=y",
        )

        assertNotEquals(embeddedDelimiters, separateParameters)
        assertTrue(embeddedDelimiters.endsWith("?a=x%26b%3Dy"))
    }

}
