package com.github.mytv.dv.domain.playback

import com.github.mytv.dv.domain.model.VideoItem
import com.github.mytv.dv.domain.pagination.PaginatedListState

/** Mirrors n5/k0's recommendation-only width >= height rule without altering pagination. */
object RecommendationFilter {
    fun apply(page: PaginatedListState<VideoItem>, shouldHidePortraitVideos: Boolean): PaginatedListState<VideoItem> =
        if (!shouldHidePortraitVideos) page else page.copy(items = page.items.filter {
            it.video?.let { video -> video.width >= video.height } == true
        })
}
