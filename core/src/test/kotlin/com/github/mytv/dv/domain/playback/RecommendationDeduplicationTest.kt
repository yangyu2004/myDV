package com.github.mytv.dv.domain.playback

import com.github.mytv.dv.domain.model.VideoItem
import com.github.mytv.dv.domain.model.VideoMedia
import com.github.mytv.dv.domain.pagination.Page
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationDeduplicationTest {

    private fun landscapeVideo(id: String): VideoItem =
        VideoItem(videoId = id, video = VideoMedia(width = 1920, height = 1080))

    private fun portraitVideo(id: String): VideoItem =
        VideoItem(videoId = id, video = VideoMedia(width = 720, height = 1280))

    @Test
    fun `clean history keeps cursor zero and preserves all videos`() = runBlocking {
        val fetchedCursors = mutableListOf<Long>()
        var resolvedOffset = -1L
        val page = RecommendationDeduplicator.loadFilteredPage(
            requestCursor = 0L,
            excludedIds = emptySet(),
            coldStartOffset = 6L,
            fetchPage = { cursor ->
                fetchedCursors.add(cursor)
                Page(listOf(landscapeVideo("v1"), landscapeVideo("v2")), cursor + 1L, hasMore = true)
            },
            onColdStartOffsetResolved = { resolvedOffset = it },
        )

        assertEquals(listOf(0L), fetchedCursors)
        assertEquals(0L, resolvedOffset)
        assertEquals(listOf("v1", "v2"), page.items.map { it.videoId })
        assertEquals(1L, page.nextCursor)
        assertTrue(page.hasMore)
    }

    @Test
    fun `filters watched videos and skips portrait ones while advancing batches`() = runBlocking {
        val fetchedCursors = mutableListOf<Long>()
        var resolvedOffset = -1L
        val batches = mapOf(
            3L to Page(
                items = listOf(
                    landscapeVideo("seen-1"),
                    landscapeVideo("seen-2"),
                    portraitVideo("portrait-1"),
                    landscapeVideo("fresh-1"),
                ),
                nextCursor = 6L,
                hasMore = true,
            ),
            6L to Page(
                items = listOf(
                    landscapeVideo("fresh-1"),
                    landscapeVideo("fresh-2"),
                    landscapeVideo("fresh-3"),
                ),
                nextCursor = 9L,
                hasMore = true,
            ),
        )

        val page = RecommendationDeduplicator.loadFilteredPage(
            requestCursor = 0L,
            excludedIds = setOf("seen-1", "seen-2"),
            coldStartOffset = 3L,
            isVisibleCandidate = { it.video?.let { v -> v.width >= v.height } == true },
            minVisibleUnseenItems = 3,
            maxExtraPageAdvances = 2,
            fetchPage = { cursor ->
                fetchedCursors.add(cursor)
                batches[cursor] ?: Page(emptyList(), cursor + 1L, hasMore = false)
            },
            onColdStartOffsetResolved = { resolvedOffset = it },
        )

        assertEquals(listOf(3L, 6L), fetchedCursors)
        assertEquals(6L, resolvedOffset)
        assertEquals(
            listOf("portrait-1", "fresh-1", "fresh-2", "fresh-3"),
            page.items.map { it.videoId },
        )
        assertEquals(9L, page.nextCursor)
        assertTrue(page.hasMore)
    }

    @Test
    fun `empty batch at nonzero cold start offset falls back to zero`() = runBlocking {
        val fetchedCursors = mutableListOf<Long>()
        var resolvedOffset = -1L
        val page = RecommendationDeduplicator.loadFilteredPage(
            requestCursor = 0L,
            excludedIds = setOf("seen-1"),
            coldStartOffset = 6L,
            minVisibleUnseenItems = 2,
            fetchPage = { cursor ->
                fetchedCursors.add(cursor)
                if (cursor == 6L) {
                    Page(emptyList(), 7L, hasMore = false)
                } else {
                    Page(listOf(landscapeVideo("seen-1"), landscapeVideo("fresh-0")), 1L, hasMore = false)
                }
            },
            onColdStartOffsetResolved = { resolvedOffset = it },
        )

        assertEquals(listOf(6L, 0L), fetchedCursors)
        assertEquals(3L, resolvedOffset)
        assertEquals(listOf("fresh-0"), page.items.map { it.videoId })
        assertFalse(page.hasMore)
    }

    @Test
    fun `falls back to raw items when every candidate batch is already watched`() = runBlocking {
        val page = RecommendationDeduplicator.loadFilteredPage(
            requestCursor = 0L,
            excludedIds = setOf("v1", "v2"),
            coldStartOffset = 0L,
            fetchPage = { Page(listOf(landscapeVideo("v1"), landscapeVideo("v2")), 1L, hasMore = false) },
        )

        assertEquals(listOf("v1", "v2"), page.items.map { it.videoId })
    }

    @Test
    fun `in memory history store bounds entries and preserves lru recency`() {
        val store = InMemoryRecommendationHistoryStore()
        store.recordWatched("acct-1", "v-1")
        assertEquals(
            InMemoryRecommendationHistoryStore.COLD_START_STEP,
            store.read("acct-1").coldStartOffset,
        )
        for (i in 2..1005) {
            store.recordWatched("acct-1", "v-$i")
        }
        store.recordWatched("acct-1", "v-10")
        store.updateColdStartOffset("acct-1", 99L)

        val snapshot = store.read("acct-1")
        assertEquals(InMemoryRecommendationHistoryStore.MAX_WATCHED_IDS, snapshot.watchedIds.size)
        assertFalse(snapshot.watchedIds.contains("v-1"))
        assertTrue(snapshot.watchedIds.contains("v-10"))
        assertTrue(snapshot.watchedIds.contains("v-1005"))
        assertEquals(InMemoryRecommendationHistoryStore.MAX_COLD_START_OFFSET, snapshot.coldStartOffset)

        store.clear("acct-1")
        assertTrue(store.read("acct-1").watchedIds.isEmpty())
        assertEquals(0L, store.read("acct-1").coldStartOffset)
    }

    @Test
    fun `baseStartCursor 1 starts clean recommendations at refresh_index 1 and falls back to 1 on empty`() = runBlocking {
        val fetched = mutableListOf<Long>()
        var nextOffset = -1L
        val cleanPage = RecommendationDeduplicator.loadFilteredPage(
            requestCursor = 0L,
            excludedIds = emptySet(),
            coldStartOffset = 6L,
            baseStartCursor = RecommendationDeduplicator.DEFAULT_BASE_REFRESH_INDEX,
            fetchPage = { cursor ->
                fetched += cursor
                Page(listOf(landscapeVideo("v1")), cursor + 1L, hasMore = true)
            },
            onColdStartOffsetResolved = { nextOffset = it },
        )
        assertEquals(listOf(1L), fetched)
        assertEquals(0L, nextOffset)
        assertEquals(2L, cleanPage.nextCursor)

        fetched.clear()
        val fallbackPage = RecommendationDeduplicator.loadFilteredPage(
            requestCursor = 0L,
            excludedIds = setOf("v1"),
            coldStartOffset = 6L,
            baseStartCursor = RecommendationDeduplicator.DEFAULT_BASE_REFRESH_INDEX,
            fetchPage = { cursor ->
                fetched += cursor
                if (cursor == 7L) Page(emptyList(), 8L, hasMore = false)
                else Page(listOf(landscapeVideo("v2")), 2L, hasMore = false)
            },
            onColdStartOffsetResolved = { nextOffset = it },
        )
        assertEquals(listOf(7L, 1L), fetched)
        assertEquals(3L, nextOffset)
        assertEquals(listOf("v2"), fallbackPage.items.map { it.videoId })
    }
}
