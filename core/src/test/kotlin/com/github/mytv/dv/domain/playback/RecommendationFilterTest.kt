package com.github.mytv.dv.domain.playback

import com.github.mytv.dv.domain.model.*
import com.github.mytv.dv.domain.pagination.PaginatedListState
import kotlin.test.*

class RecommendationFilterTest {
    private fun video(id: String, width: Int, height: Int) = VideoItem(videoId = id, video = VideoMedia(width = width, height = height))
    @Test fun `hide portrait preserves landscape square and legacy unknown size`() {
        val page = PaginatedListState(items = listOf(video("landscape", 1920,1080),video("portrait",1080,1920),video("square",100,100),video("unknown",0,0)), nextCursor = 4)
        assertEquals(listOf("landscape", "square", "unknown"), RecommendationFilter.apply(page, true).items.map { it.videoId })
        assertEquals(page, RecommendationFilter.apply(page, false))
    }
    @Test fun `empty filtered page still allows later pages`() {
        val page = PaginatedListState(items = listOf(video("portrait",1080,1920)), nextCursor = 2, hasMore = true)
        val filtered = RecommendationFilter.apply(page, true)
        assertTrue(filtered.items.isEmpty()); assertTrue(filtered.hasMore); assertEquals(2, filtered.nextCursor)
    }
}
