package com.github.mytv.dv.feature.browser

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.mytv.dv.domain.model.HotSearchTerm
import com.github.mytv.dv.domain.model.LiveRoom
import com.github.mytv.dv.domain.model.VideoItem
import com.github.mytv.dv.domain.pagination.PageLoadError
import com.github.mytv.dv.domain.search.SearchTopic
import com.github.mytv.dv.feature.common.LiveRoomCard
import com.github.mytv.dv.feature.common.ObserveGridAutoPagination
import com.github.mytv.dv.feature.common.TvActionButton
import com.github.mytv.dv.feature.common.TvCinemaTokens
import com.github.mytv.dv.feature.common.TvErrorBanner
import com.github.mytv.dv.feature.common.TvPaginationLoadingBar
import com.github.mytv.dv.feature.common.TvStatusCard
import com.github.mytv.dv.feature.common.VideoMediaCard
import com.github.mytv.dv.feature.common.formatCount
import com.github.mytv.dv.feature.library.message
import com.github.mytv.dv.feature.navigation.SyncGridReturnFocus
import com.github.mytv.dv.feature.navigation.rememberGridReturnFocus
import com.github.mytv.dv.feature.navigation.restoreGridReturnFocus

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiscoveryScreen(
    state: BrowserUiState,
    onSearch: () -> Unit,
    onSearchTerm: (String) -> Unit,
    onPlay: (VideoItem) -> Unit,
    onLiveRoom: (LiveRoom) -> Unit,
    onNext: () -> Unit,
    onRefresh: () -> Unit,
    onSearchLanding: () -> Unit = {},
    overrideReturnKey: String? = null,
    onOverrideReturnConsumed: () -> Unit = {},
    onOpenLogin: (() -> Unit)? = null,
    onStartPairing: (() -> Unit)? = null,
    onOpenWebQr: (() -> Unit)? = null,
    onRetrySavedSession: (() -> Unit)? = null,
) {
    val isLive = state.section == BrowserSection.LIVE
    val isGuestLiveGate = isLive && state.isGuest
    val isSearch = state.section == BrowserSection.SEARCH
    val showHotSearches = isSearch && state.searchQuery.isEmpty()
    val isLoading = if (isLive) state.isLoadingLiveRooms else state.videos.isLoading
    val error = state.discoveryError ?: state.videos.error?.message(state.isGuest)

    val subtitle = when {
        isLive -> "关注主播实时动态 · 播放中按上下键切换直播间"
        showHotSearches -> "精选兴趣分类胶囊 · 抖音实时热搜风云榜"
        isSearch -> "关键词检索结果 · 支持遥控器确认播放"
        else -> "为你精选大屏短视频 · 播放中按上下键连播切集"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 16.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = when {
                        isLive -> "关注的直播"
                        isSearch -> state.searchQuery.ifEmpty { "热搜" }
                        else -> "为你推荐"
                    },
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            if (isSearch) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showHotSearches) {
                        TvActionButton(
                            text = "刷新",
                            leadingGlyph = "↻",
                            onClick = { if (!isLoading) onRefresh() },
                        )
                    } else {
                        TvActionButton(
                            text = "热门搜索",
                            onClick = onSearchLanding,
                        )
                    }
                    TvActionButton(
                        text = "输入关键词",
                        isPrimary = true,
                        leadingGlyph = "⌕",
                        onClick = onSearch,
                    )
                }
            } else if (!isGuestLiveGate) {
                TvActionButton(
                    text = "刷新",
                    leadingGlyph = "↻",
                    onClick = { if (!isLoading) onRefresh() },
                )
            }
        }

        if (isLoading) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
        }
        error?.let { TvErrorBanner(it) }

        val returnFocus = rememberGridReturnFocus(overrideReturnKey, onOverrideReturnConsumed)
        val gridState = rememberLazyGridState()
        val itemKeys = remember(showHotSearches, isLive, state.liveRooms, state.videos.items) {
            when {
                showHotSearches -> emptyList()
                isLive -> state.liveRooms.map { it.roomId }
                else -> state.videos.items.map { it.videoId }
            }
        }
        SyncGridReturnFocus(returnFocus, gridState, itemKeys)
        if (!isLive && !showHotSearches) {
            ObserveGridAutoPagination(
                gridState = gridState,
                pageEntryId = state.pageEntryId,
                sourceKey = "${state.section.name}:${state.searchQuery}",
                itemCount = state.videos.items.size,
                nextCursor = state.videos.nextCursor,
                hasMore = state.videos.hasMore,
                isLoading = state.videos.isLoading,
                hasError = state.videos.error != null || state.discoveryError != null,
                firstItemKey = state.videos.items.firstOrNull()?.videoId,
                onLoadMore = onNext,
            )
        }

        val minCellWidth = when {
            showHotSearches -> 380.dp
            isLive -> 240.dp
            else -> 196.dp
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minCellWidth),
            state = gridState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when {
                showHotSearches -> {
                    item(key = "hot-topics-panel", span = { GridItemSpan(maxLineSpan) }) {
                        HotTopicsSectionCard(onSearchTerm = onSearchTerm)
                    }
                    item(key = "hot-rank-header", span = { GridItemSpan(maxLineSpan) }) {
                        SectionTitleRow(
                            title = "热搜榜",
                            subtitle = "全站实时热度排行",
                        )
                    }
                    items(
                        items = state.hotSearches,
                        key = { "hot/${it.rank}/${it.keyword}" },
                    ) { term ->
                        HotSearchRankCard(
                            term = term,
                            onClick = { onSearchTerm(term.keyword) },
                        )
                    }
                    if (state.hotSearches.isEmpty() && !isLoading && error == null) {
                        item(key = "hot-rank-empty", span = { GridItemSpan(maxLineSpan) }) {
                            TvStatusCard(
                                title = "暂无热搜榜单",
                                subtitle = "可点击上方精选分类或输入关键词直接搜索",
                            )
                        }
                    }
                }
                isLive -> if (isGuestLiveGate) {
                    item(key = "guest-live-login-card", span = { GridItemSpan(maxLineSpan) }) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.75f)),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp, vertical = 22.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    text = "「关注的直播」需先登录抖音账号",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "当前处于游客浏览模式，仍可正常观看推荐短视频与搜索内容；登录后即可查看你关注主播的实时直播",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (onOpenLogin != null || onStartPairing != null || onOpenWebQr != null || (state.canRetrySavedSession && onRetrySavedSession != null)) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        if (onOpenLogin != null) {
                                            TvActionButton(
                                                text = "登录",
                                                isPrimary = true,
                                                onClick = onOpenLogin,
                                            )
                                        }
                                        if (onStartPairing != null) {
                                            TvActionButton(
                                                text = "手机扫码登录",
                                                onClick = onStartPairing,
                                            )
                                        }
                                        if (onOpenWebQr != null) {
                                            TvActionButton(
                                                text = "网页直扫登录",
                                                onClick = onOpenWebQr,
                                            )
                                        }
                                        if (state.canRetrySavedSession && onRetrySavedSession != null) {
                                            TvActionButton(
                                                text = "重试已保存的登录",
                                                onClick = onRetrySavedSession,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else items(state.liveRooms, key = { it.roomId }) { room ->
                    LiveRoomCard(
                        room = room,
                        modifier = Modifier.restoreGridReturnFocus(returnFocus, room.roomId),
                    ) {
                        returnFocus.recordActivation(room.roomId)
                        onLiveRoom(room)
                    }
                }
                else -> items(state.videos.items, key = { it.videoId }) { video ->
                    VideoMediaCard(
                        video = video,
                        modifier = Modifier.restoreGridReturnFocus(returnFocus, video.videoId),
                    ) {
                        returnFocus.recordActivation(video.videoId)
                        onPlay(video)
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val isEmpty = if (isLive) state.liveRooms.isEmpty() else state.videos.items.isEmpty()
                    val hasMore = !isLive && state.videos.hasMore
                    if (!isLoading && isEmpty && !hasMore && error == null && !showHotSearches && !isGuestLiveGate) {
                        TvStatusCard(
                            title = if (isLive) "暂无关注的直播" else "暂无内容",
                            subtitle = if (isLive) "你关注的主播当前未开播，稍后刷新再看看" else "试试刷新页面或切换其他频道浏览",
                        )
                    }
                    if (!isLive && !showHotSearches) {
                        when {
                            isLoading && state.videos.items.isNotEmpty() -> {
                                TvPaginationLoadingBar()
                            }
                            state.videos.error != null || state.videos.hasMore -> {
                                FlowRow(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    TvActionButton(
                                        text = if (state.videos.error != null) "重试加载" else "加载更多",
                                        isPrimary = state.videos.error != null,
                                        onClick = { if (!isLoading) onNext() },
                                        modifier = Modifier.widthIn(min = 240.dp),
                                    )
                                    if (state.isGuest && state.videos.error == PageLoadError.LOGIN_REQUIRED && onOpenLogin != null) {
                                        TvActionButton(
                                            text = "登录账号",
                                            onClick = onOpenLogin,
                                        )
                                    }
                                }
                            }
                            state.videos.items.isNotEmpty() -> {
                                Text(
                                    text = "已加载全部内容",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .padding(vertical = 4.dp)
                                        .clearAndSetSemantics {},
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HotTopicsSectionCard(onSearchTerm: (String) -> Unit) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = if (isDark) TvCinemaTokens.DarkCard else MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SectionTitleRow(
                title = "热门搜索",
                subtitle = "精选频道一键直达",
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SearchTopic.entries.forEach { topic ->
                    TvActionButton(
                        text = topic.keyword,
                        onClick = { onSearchTerm(topic.keyword) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitleRow(title: String, subtitle: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(4.dp)
                .height(18.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(TvCinemaTokens.CoralRed),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

@Composable
private fun HotSearchRankCard(
    term: HotSearchTerm,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.03f else 1f,
        animationSpec = tween(durationMillis = 140),
        label = "hotRankScale",
    )
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val containerColor = when {
        isFocused -> if (isDark) TvCinemaTokens.DarkFocused else MaterialTheme.colorScheme.primaryContainer
        else -> if (isDark) TvCinemaTokens.DarkCard else MaterialTheme.colorScheme.surface
    }
    val borderStroke = if (isFocused) {
        BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f))
    }

    val isPinnedTop = term.rank <= 0
    val badgeColor = when {
        isPinnedTop -> TvCinemaTokens.CoralRed.copy(alpha = 0.22f)
        term.rank == 1 -> TvCinemaTokens.CoralRed
        term.rank == 2 -> TvCinemaTokens.AmberRank2
        term.rank == 3 -> TvCinemaTokens.GoldRank3
        else -> if (isDark) TvCinemaTokens.DarkElevated else MaterialTheme.colorScheme.surfaceVariant
    }
    val badgeTextColor = when {
        isPinnedTop -> TvCinemaTokens.CoralRedBright
        term.rank == 1 || term.rank == 2 -> Color.White
        term.rank == 3 -> Color(0xFF1F1400)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val badgeLabel = if (isPinnedTop) "顶" else term.rank.toString()

    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { isFocused = it.isFocused }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        border = borderStroke,
        shadowElevation = if (isFocused) 8.dp else 1.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(badgeColor)
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = badgeLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.ExtraBold,
                    color = badgeTextColor,
                )
            }
            Text(
                text = term.keyword,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (term.popularity > 0L) {
                Text(
                    text = "${formatCount(term.popularity)} 热度",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (term.rank in 1..3 || isPinnedTop) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    softWrap = false,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
        }
    }
}
