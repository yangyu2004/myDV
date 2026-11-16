package com.github.mytv.dv.feature.player

import androidx.media3.common.util.UnstableApi
import com.github.mytv.dv.domain.model.VideoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class PlaybackPlaylistPlannerTest {

    @Test
    fun buildAdjacentWindowCapturesOnePastActiveAndTwoAhead() {
        val items = (0..5).map { idx -> VideoItem(videoId = "v$idx") }
        val result = PlaybackPlaylistPlanner.buildAdjacentWindow(
            items = items,
            selectedIndex = 2,
            activeMediaId = "v2",
            activeUrl = "https://cdn.example/v2.mp4",
            activeMimeType = null,
        ) { neighbor ->
            QueuedMediaItem(
                mediaId = neighbor.videoId,
                url = "https://cdn.example/${neighbor.videoId}.mp4",
            )
        }

        assertEquals(1, result.activeIndex)
        assertEquals(listOf("v1", "v2", "v3", "v4"), result.items.map { it.mediaId })
        assertEquals(
            listOf(
                "https://cdn.example/v1.mp4",
                "https://cdn.example/v2.mp4",
                "https://cdn.example/v3.mp4",
                "https://cdn.example/v4.mp4",
            ),
            result.items.map { it.url },
        )
    }

    @Test
    fun buildAdjacentWindowSkipsUnresolvableNeighborsAtBoundaries() {
        val items = listOf(
            VideoItem(videoId = "v0"),
            VideoItem(videoId = "v1"),
            VideoItem(videoId = "v2"),
        )
        val result = PlaybackPlaylistPlanner.buildAdjacentWindow(
            items = items,
            selectedIndex = 0,
            activeMediaId = "v0",
            activeUrl = "https://cdn.example/v0.mp4",
            activeMimeType = null,
        ) { neighbor ->
            if (neighbor.videoId == "v1") {
                null
            } else {
                QueuedMediaItem("v2", "https://cdn.example/v2.mp4")
            }
        }

        assertEquals(0, result.activeIndex)
        assertEquals(listOf("v0", "v2"), result.items.map { it.mediaId })
    }

    @Test
    fun findMatchingIndexRequiresBothMatchingMediaIdAndUrl() {
        val existing = listOf(
            "v1" to "https://cdn.example/v1-720.mp4",
            "v2" to "https://cdn.example/v2-1080.mp4",
        )
        assertEquals(
            1,
            PlaybackPlaylistPlanner.findMatchingIndex(existing, "v2", "https://cdn.example/v2-1080.mp4"),
        )
        assertEquals(
            -1,
            PlaybackPlaylistPlanner.findMatchingIndex(existing, "v2", "https://cdn.example/v2-720.mp4"),
        )
    }

    @Test
    fun computeTrailingSyncPlanPreservesMatchingPrefixAndAppendsNewItems() {
        val existingTrailing = listOf(
            "v2" to "https://cdn.example/v2.mp4",
            "v3-old" to "https://cdn.example/v3-old.mp4",
        )
        val desiredTrailing = listOf(
            QueuedMediaItem("v2", "https://cdn.example/v2.mp4"),
            QueuedMediaItem("v3", "https://cdn.example/v3.mp4"),
            QueuedMediaItem("v4", "https://cdn.example/v4.mp4"),
        )

        val plan = PlaybackPlaylistPlanner.computeTrailingSyncPlan(existingTrailing, desiredTrailing)
        assertEquals(1, plan.keepTrailingCount)
        assertEquals(listOf("v3", "v4"), plan.itemsToAppend.map { it.mediaId })
    }

    @Test
    fun computeAutoTransitionStepComputesForwardDistanceAndFallsBackToOne() {
        val queue = listOf("v0", "v1", "v2", "v3")
        assertEquals(1, PlaybackPlaylistPlanner.computeAutoTransitionStep(queue, "v1", "v2"))
        assertEquals(2, PlaybackPlaylistPlanner.computeAutoTransitionStep(queue, "v1", "v3"))
        assertEquals(1, PlaybackPlaylistPlanner.computeAutoTransitionStep(queue, "v3", "unknown"))
    }

    @Test
    fun isForeignQueuedSourceUriIdentifiesOnlySpeculativeNeighborFailures() {
        val activeUrl = "https://cdn.example/active.mp4"
        val neighborUrl = "https://cdn.example/next1.mp4"
        val queuedUrls = setOf(activeUrl, neighborUrl)

        assertTrue(
            PlaybackPlaylistPlanner.isForeignQueuedSourceUri(
                failingUri = neighborUrl,
                activeUrl = activeUrl,
                queuedUrls = queuedUrls,
            ),
        )
        assertFalse(
            PlaybackPlaylistPlanner.isForeignQueuedSourceUri(
                failingUri = activeUrl,
                activeUrl = activeUrl,
                queuedUrls = queuedUrls,
            ),
        )
        assertFalse(
            PlaybackPlaylistPlanner.isForeignQueuedSourceUri(
                failingUri = "https://cdn.example/unrelated.mp4",
                activeUrl = activeUrl,
                queuedUrls = queuedUrls,
            ),
        )
        assertFalse(
            PlaybackPlaylistPlanner.isForeignQueuedSourceUri(
                failingUri = neighborUrl,
                activeUrl = "",
                queuedUrls = queuedUrls,
            ),
        )
        assertFalse(
            PlaybackPlaylistPlanner.isForeignQueuedSourceUri(
                failingUri = null,
                activeUrl = activeUrl,
                queuedUrls = queuedUrls,
            ),
        )
    }

    @Test
    fun buildAdjacentWindowRespectsLowRamZeroPastOneAheadBounds() {
        val items = (0..4).map { idx -> VideoItem(videoId = "v$idx") }
        val result = PlaybackPlaylistPlanner.buildAdjacentWindow(
            items = items,
            selectedIndex = 2,
            activeMediaId = "v2",
            activeUrl = "https://cdn.example/v2.mp4",
            activeMimeType = null,
            maxPastItems = 0,
            maxAheadItems = 1,
        ) { neighbor ->
            QueuedMediaItem(
                mediaId = neighbor.videoId,
                url = "https://cdn.example/${neighbor.videoId}.mp4",
            )
        }

        assertEquals(0, result.activeIndex)
        assertEquals(listOf("v2", "v3"), result.items.map { it.mediaId })
    }
}
