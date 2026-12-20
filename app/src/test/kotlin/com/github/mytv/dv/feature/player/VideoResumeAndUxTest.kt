package com.github.mytv.dv.feature.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoResumeAndUxTest {
    @Test
    fun normalizeSavablePositionRespectsHeadTailAndEndedBoundaries() {
        assertNull(VideoResumePolicy.normalizeSavablePosition(0L, 60_000L))
        assertNull(VideoResumePolicy.normalizeSavablePosition(1_499L, 60_000L))
        assertEquals(1_500L, VideoResumePolicy.normalizeSavablePosition(1_500L, 60_000L))
        assertEquals(42_300L, VideoResumePolicy.normalizeSavablePosition(42_300L, 60_000L))
        assertEquals(57_999L, VideoResumePolicy.normalizeSavablePosition(57_999L, 60_000L))
        assertNull(VideoResumePolicy.normalizeSavablePosition(58_000L, 60_000L))
        assertNull(VideoResumePolicy.normalizeSavablePosition(59_500L, 60_000L))
        assertNull(VideoResumePolicy.normalizeSavablePosition(25_000L, 60_000L, hasEnded = true))

        // Unknown duration keeps mid-playback progress once past the minimum threshold.
        assertNull(VideoResumePolicy.normalizeSavablePosition(1_000L, 0L))
        assertEquals(15_000L, VideoResumePolicy.normalizeSavablePosition(15_000L, 0L))

        // Very short clip whose remaining duration is already inside the end replay margin restarts cleanly.
        assertNull(VideoResumePolicy.normalizeSavablePosition(1_800L, 3_000L))
    }

    @Test
    fun videoResumeMemoryEvictsOldestEntriesAndClearsFinishedVideos() {
        val memory = VideoResumeMemory(maxEntries = 100)
        for (i in 1..105) {
            memory.record("video-$i", positionMillis = 10_000L + i, durationMillis = 120_000L)
        }
        assertEquals(100, memory.size)
        for (i in 1..5) {
            assertNull("Expected oldest entry video-$i to be evicted", memory["video-$i"])
        }
        assertEquals(10_006L, memory["video-6"])
        assertEquals(10_105L, memory["video-105"])

        // Updating an existing entry refreshes recency so it survives the next eviction.
        memory.record("video-6", positionMillis = 33_000L, durationMillis = 120_000L)
        memory.record("video-106", positionMillis = 20_000L, durationMillis = 120_000L)
        assertEquals(100, memory.size)
        assertEquals(33_000L, memory["video-6"])
        assertNull("Expected unrefreshed video-7 to be evicted", memory["video-7"])

        // Natural completion or seeking near the end removes any previously saved checkpoint.
        memory.record("video-6", positionMillis = 118_500L, durationMillis = 120_000L)
        assertNull(memory["video-6"])
        memory.record("video-10", positionMillis = 0L, durationMillis = 120_000L, hasEnded = true)
        assertNull(memory["video-10"])

        // Saved-state round-trip keeps valid entries intact.
        val saved = memory.toSavedList()
        val restored = VideoResumeMemory.fromSavedList(saved, maxEntries = 100)
        assertEquals(memory.size, restored.size)
        assertEquals(20_000L, restored["video-106"])
        assertNull(restored["video-6"])

        restored.clearAll()
        assertEquals(0, restored.size)
        assertNull(restored["video-106"])
    }

    @Test
    fun adjacentBoundaryHintReportsOnlyRealListBoundaries() {
        assertEquals(
            "已是第一条视频",
            resolveAdjacentBoundaryHint(
                selectedIndex = 0,
                itemCount = 5,
                offset = -1,
                hasMore = true,
                isWaitingForNext = false,
            ),
        )
        assertNull(
            resolveAdjacentBoundaryHint(
                selectedIndex = 1,
                itemCount = 5,
                offset = -1,
                hasMore = true,
                isWaitingForNext = false,
            ),
        )
        assertEquals(
            "已是最后一条视频",
            resolveAdjacentBoundaryHint(
                selectedIndex = 4,
                itemCount = 5,
                offset = 1,
                hasMore = false,
                isWaitingForNext = false,
            ),
        )
        assertNull(
            resolveAdjacentBoundaryHint(
                selectedIndex = 4,
                itemCount = 5,
                offset = 1,
                hasMore = true,
                isWaitingForNext = false,
            ),
        )
        assertNull(
            resolveAdjacentBoundaryHint(
                selectedIndex = 4,
                itemCount = 5,
                offset = 1,
                hasMore = false,
                isWaitingForNext = true,
            ),
        )
        assertEquals(
            "已是第一个直播间",
            resolveAdjacentBoundaryHint(
                selectedIndex = 0,
                itemCount = 3,
                offset = -1,
                hasMore = false,
                isWaitingForNext = false,
                noun = "个直播间",
            ),
        )
        assertEquals(
            "已是最后一个直播间",
            resolveAdjacentBoundaryHint(
                selectedIndex = 2,
                itemCount = 3,
                offset = 1,
                hasMore = false,
                isWaitingForNext = false,
                noun = "个直播间",
            ),
        )
    }

    @Test
    fun overlayTimeBadgeFormatsMinutesHoursAndClampsOverflow() {
        assertNull(formatOverlayTimeBadge(10_000L, 0L))
        assertNull(formatOverlayTimeBadge(0L, -100L))
        assertEquals("00:42 / 03:15", formatOverlayTimeBadge(42_000L, 195_000L))
        assertEquals("01:02:05 / 01:30:00", formatOverlayTimeBadge(3_725_000L, 5_400_000L))
        assertEquals("03:15 / 03:15", formatOverlayTimeBadge(250_000L, 195_000L))
        assertEquals("00:00 / 03:15", formatOverlayTimeBadge(-5_000L, 195_000L))
    }
}
