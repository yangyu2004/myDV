package com.github.mytv.dv.feature.browser

import com.github.mytv.dv.domain.model.UserProfile
import com.github.mytv.dv.domain.model.VideoItem
import com.github.mytv.dv.domain.pagination.PaginatedListController

/** Retains loaded pages and cursors while their request/collection jobs are cancelled. */
internal data class BrowserPageSnapshot(
    val state: BrowserUiState,
    val videoPages: PaginatedListController<VideoItem>?,
    val followingPages: PaginatedListController<UserProfile>?,
    val pendingRestoration: BrowserPageRoute? = null,
    val isLoadingHotSearches: Boolean = false,
)
