package com.github.mytv.dv.feature.browser

import com.github.mytv.dv.domain.model.HotSearchTerm
import com.github.mytv.dv.domain.model.LiveRoom
import com.github.mytv.dv.domain.model.UserProfile
import com.github.mytv.dv.domain.model.VideoItem
import com.github.mytv.dv.domain.pagination.PaginatedListState
import com.github.mytv.dv.feature.library.LibraryTab

enum class BrowserSection(val label: String) { RECOMMENDED("推荐"), SEARCH("搜索"), LIVE("直播"), LIBRARY("我的") }

data class BrowserUiState(
    val pageEntryId: Long = 0,
    val isRestoringPage: Boolean = false,
    val restorationError: String? = null,
    val hasPreviousPage: Boolean = false,
    val retainedPageIds: Set<Long> = emptySet(),
    val currentUser: UserProfile? = null,
    val isGuest: Boolean = false,
    val canRetrySavedSession: Boolean = false,
    val noticeMessage: String? = null,
    val viewedUser: UserProfile? = null,
    val isLoadingProfile: Boolean = false,
    val profileError: String? = null,
    val section: BrowserSection = BrowserSection.RECOMMENDED,
    val selectedTab: LibraryTab = LibraryTab.PUBLISHED,
    val videos: PaginatedListState<VideoItem> = PaginatedListState(),
    val following: PaginatedListState<UserProfile> = PaginatedListState(),
    val playingVideoId: String? = null,
    val playingLiveRoom: LiveRoom? = null,
    val isWaitingForNextVideo: Boolean = false,
    val videoDetail: VideoItem? = null,
    val isDetailVisible: Boolean = false,
    val isLoadingDetail: Boolean = false,
    val detailError: String? = null,
    val searchHistory: List<String> = emptyList(),
    val searchHistoryError: String? = null,
    val searchQuery: String = "",
    val suggestions: List<String> = emptyList(),
    val hotSearches: List<HotSearchTerm> = emptyList(),
    val liveRooms: List<LiveRoom> = emptyList(),
    val isLoadingLiveRooms: Boolean = false,
    val discoveryError: String? = null,
    val isAuthenticating: Boolean = false,
    val authenticationError: String? = null,
    val interactionError: String? = null,
    val navigationSessionId: String = "",
)
