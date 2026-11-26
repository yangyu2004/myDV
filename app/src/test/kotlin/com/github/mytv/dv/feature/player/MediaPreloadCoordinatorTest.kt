package com.github.mytv.dv.feature.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import com.github.mytv.dv.app.MyDvApplication
import com.github.mytv.dv.playback.DeviceMemoryPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class MediaPreloadCoordinatorTest {

    @Test
    fun extractUpcomingItemsTakesOnlyItemsAfterActiveAndSkipsExcluded() {
        val queue = listOf(
            QueuedMediaItem("v0", "https://www.douyin.com/aweme/v1/play/?video_id=0"),
            QueuedMediaItem("v1", "https://www.douyin.com/aweme/v1/play/?video_id=1"),
            QueuedMediaItem("v2", "https://www.douyin.com/aweme/v1/play/?video_id=2"),
            QueuedMediaItem("v3", "https://www.douyin.com/aweme/v1/play/?video_id=3"),
            QueuedMediaItem("v4", "https://www.douyin.com/aweme/v1/play/?video_id=4"),
        )
        val upcoming = MediaPreloadPlanner.extractUpcomingItems(
            adjacentQueue = queue,
            activeMediaId = "v1",
            excludedUrls = setOf("https://www.douyin.com/aweme/v1/play/?video_id=2"),
            maxAheadItems = 2,
        )
        assertEquals(listOf("v3", "v4"), upcoming.map { it.mediaId })
    }

    @Test
    fun computeWindowDiffRetainsStillRelevantItemsAndDropsFailedOrExpired() {
        val existing = setOf(
            PreloadSourceKey("v1", "https://cdn.example/v1.mp4"),
            PreloadSourceKey("v2", "https://cdn.example/v2.mp4"),
        )
        val upcoming = listOf(
            QueuedMediaItem("v2", "https://cdn.example/v2.mp4"),
            QueuedMediaItem("v3", "https://cdn.example/v3.mp4"),
            QueuedMediaItem("v4", "https://cdn.example/v4.mp4"),
        )
        val failed = setOf(PreloadSourceKey("v3", "https://cdn.example/v3.mp4"))

        val diff = MediaPreloadPlanner.computeWindowDiff(
            existingKeys = existing,
            upcomingItems = upcoming,
            failedKeys = failed,
        )

        assertEquals(listOf(PreloadSourceKey("v1", "https://cdn.example/v1.mp4")), diff.keysToRemove)
        assertEquals(listOf("v4"), diff.itemsToAdd.map { it.mediaId })
        assertEquals(
            mapOf(
                PreloadSourceKey("v2", "https://cdn.example/v2.mp4") to 1,
                PreloadSourceKey("v4", "https://cdn.example/v4.mp4") to 2,
            ),
            diff.aheadOffsetByKey,
        )
    }

    @Test
    fun orderDiskPreloadUrlsExcludesManagedSourcesToPreventSimpleCacheWriteLockContention() {
        val urls = listOf(
            "https://www.douyin.com/aweme/v1/play/?video_id=1&sign=abc",
            "https://www.douyin.com/aweme/v1/play/?video_id=2&sign=def",
            "https://www.douyin.com/aweme/v1/play/?video_id=3&sign=ghi",
        )
        // Low-RAM tier (+1 managed): +1 (even with rotated signing query) is excluded so VideoPreloader warms +2/+3.
        val lowFiltered = MediaPreloadPlanner.orderDiskPreloadUrls(
            preloadUrls = urls,
            primaryPreloadUrl = "https://www.douyin.com/aweme/v1/play/?video_id=1&sign=rotated",
        )
        assertEquals(
            listOf(
                "https://www.douyin.com/aweme/v1/play/?video_id=2&sign=def",
                "https://www.douyin.com/aweme/v1/play/?video_id=3&sign=ghi",
            ),
            lowFiltered,
        )

        // Single-item list where +1 is managed yields emptyList so VideoPreloader does not block on +1's cache lock.
        assertEquals(
            emptyList<String>(),
            MediaPreloadPlanner.orderDiskPreloadUrls(listOf(urls[0]), urls[0]),
        )

        // MID/HIGH tier (+1 and +2 both managed): excludes both so VideoPreloader warms +3 without lock contention.
        assertEquals(
            listOf(urls[2]),
            MediaPreloadPlanner.orderDiskPreloadUrls(
                preloadUrls = urls,
                managedUrls = listOf(urls[0], urls[1]),
            ),
        )

        // When primary source preload fails/is absent, VideoPreloader keeps all URLs as fallback.
        assertEquals(
            urls,
            MediaPreloadPlanner.orderDiskPreloadUrls(urls, primaryPreloadUrl = null),
        )
    }

    @Test
    fun bufferForPlaybackSeparatesLiveCushionFromVodFastStart() {
        assertEquals(VOD_BUFFER_FOR_PLAYBACK_MS, resolveBufferForPlaybackMs(isLive = false))
        assertEquals(LIVE_BUFFER_FOR_PLAYBACK_MS, resolveBufferForPlaybackMs(isLive = true))
        assertTrue(LIVE_BUFFER_FOR_PLAYBACK_MS > VOD_BUFFER_FOR_PLAYBACK_MS)
    }

    @Suppress("DEPRECATION")
    @Test
    fun recommendationHistoryFlushThresholdCoversRunningLowAndBackground() {
        assertFalse(MyDvApplication.shouldFlushRecommendationHistory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
        assertTrue(MyDvApplication.shouldFlushRecommendationHistory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertTrue(MyDvApplication.shouldFlushRecommendationHistory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertTrue(MyDvApplication.shouldFlushRecommendationHistory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertTrue(MyDvApplication.shouldFlushRecommendationHistory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
    }

    @Test
    fun statusForAheadOffsetMatchesMemoryTierBudgets() {
        val low = DeviceMemoryPolicy.SourcePreloadPolicy.LOW
        val lowPrimary = MediaPreloadPlanner.statusForAheadOffset(low, 1)!!
        assertEquals(DefaultPreloadManager.Status.STAGE_LOADED_FOR_DURATION_MS, lowPrimary.stage)
        assertEquals(1_500L, lowPrimary.value)
        assertNull(MediaPreloadPlanner.statusForAheadOffset(low, 2))
        assertNull(MediaPreloadPlanner.statusForAheadOffset(low, 0))

        val mid = DeviceMemoryPolicy.SourcePreloadPolicy.MID
        val midPrimary = MediaPreloadPlanner.statusForAheadOffset(mid, 1)!!
        assertEquals(DefaultPreloadManager.Status.STAGE_LOADED_FOR_DURATION_MS, midPrimary.stage)
        assertEquals(2_000L, midPrimary.value)
        val midSecondary = MediaPreloadPlanner.statusForAheadOffset(mid, 2)!!
        assertEquals(DefaultPreloadManager.Status.STAGE_TRACKS_SELECTED, midSecondary.stage)

        val high = DeviceMemoryPolicy.SourcePreloadPolicy.HIGH
        val highSecondary = MediaPreloadPlanner.statusForAheadOffset(high, 2)!!
        assertEquals(DefaultPreloadManager.Status.STAGE_LOADED_FOR_DURATION_MS, highSecondary.stage)
        assertEquals(1_000L, highSecondary.value)
    }

    @Test
    fun needsRankReindexDetectsOrderInversionAndMissingLeadingSlot() {
        val k1 = PreloadSourceKey("v1", "https://cdn.example/v1.mp4")
        val k2 = PreloadSourceKey("v2", "https://cdn.example/v2.mp4")
        val k3 = PreloadSourceKey("v3", "https://cdn.example/v3.mp4")

        // Normal forward slide: v2 (rank 2) promoted to +1, v3 newly added at +2 -> no reindex needed.
        assertFalse(
            MediaPreloadPlanner.needsRankReindex(
                existingRankByKey = mapOf(k2 to 2),
                aheadOffsetByKey = mapOf(k2 to 1, k3 to 2),
            ),
        )

        // Same 2 entries swapped in order ([k1, k2] -> [k2, k1]) with no new additions -> MUST reindex.
        assertTrue(
            MediaPreloadPlanner.needsRankReindex(
                existingRankByKey = mapOf(k1 to 1, k2 to 2),
                aheadOffsetByKey = mapOf(k2 to 1, k1 to 2),
            ),
        )

        // New +1 inserted ahead of retained +2 -> MUST reindex so +1 gets lower rank than +2.
        assertTrue(
            MediaPreloadPlanner.needsRankReindex(
                existingRankByKey = mapOf(k2 to 2),
                aheadOffsetByKey = mapOf(k1 to 1, k2 to 2),
            ),
        )
    }

    @Test
    fun imageCacheBudgetMemoryBytesUsesStandardMemoryClassNotLargeHeap() {
        DeviceMemoryPolicy.memorySnapshotReader = DeviceMemoryPolicy.MemorySnapshotReader {
            DeviceMemoryPolicy.DeviceMemorySnapshot(
                isLowRamDevice = true,
                totalMemBytes = 2L * 1024L * 1024L * 1024L,
                memoryClassMb = 128,
            )
        }
        try {
            val unsafeClass = Class.forName("sun.misc.Unsafe")
            val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
            val dummyContext = unsafeClass.getMethod("allocateInstance", Class::class.java)
                .invoke(field.get(null), android.content.ContextWrapper::class.java) as android.content.Context
            val budget = MyDvApplication.ImageCacheBudget.resolve(dummyContext)
            assertEquals(0.10, budget.memoryPercent, 0.001)
            // 128 MB * 0.10 = 13,421,772 bytes (~12.8 MB), never inflated to 25.6 MB under largeHeap.
            assertEquals((128L * 1024L * 1024L * 0.10).toInt(), budget.memoryBytes)
        } finally {
            DeviceMemoryPolicy.resetReader()
        }
    }
}
