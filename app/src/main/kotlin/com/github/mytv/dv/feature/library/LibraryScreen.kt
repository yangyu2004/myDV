package com.github.mytv.dv.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.mytv.dv.domain.model.UserProfile
import com.github.mytv.dv.domain.model.VideoItem
import com.github.mytv.dv.domain.pagination.PageLoadError
import com.github.mytv.dv.feature.browser.BrowserUiState
import com.github.mytv.dv.feature.common.FollowingUserCard
import com.github.mytv.dv.feature.common.ObserveGridAutoPagination
import com.github.mytv.dv.feature.common.TvActionButton
import com.github.mytv.dv.feature.common.TvCinemaTokens
import com.github.mytv.dv.feature.common.TvErrorBanner
import com.github.mytv.dv.feature.common.TvFilterPill
import com.github.mytv.dv.feature.common.TvPaginationLoadingBar
import com.github.mytv.dv.feature.common.TvStatusCard
import com.github.mytv.dv.feature.common.TvUserAvatar
import com.github.mytv.dv.feature.common.VideoMediaCard
import com.github.mytv.dv.feature.common.formatCount
import com.github.mytv.dv.feature.navigation.SyncGridReturnFocus
import com.github.mytv.dv.feature.navigation.rememberGridReturnFocus
import com.github.mytv.dv.feature.navigation.restoreGridReturnFocus

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(
    state: BrowserUiState,
    onSelectTab: (LibraryTab) -> Unit,
    onPlay: (VideoItem) -> Unit,
    onUser: (UserProfile) -> Unit,
    onReturn: () -> Unit,
    onNext: () -> Unit,
    onRefresh: () -> Unit,
    onSettings: () -> Unit,
    onSignOut: () -> Unit,
    onNavigateBack: () -> Unit = onReturn,
    overrideReturnKey: String? = null,
    onOverrideReturnConsumed: () -> Unit = {},
    focusSelectedTab: Boolean = false,
    onOpenLogin: (() -> Unit)? = null,
    onStartPairing: (() -> Unit)? = null,
    onOpenWebQr: (() -> Unit)? = null,
    onRetrySavedSession: (() -> Unit)? = null,
) {
    val isOwner = state.currentUser?.userId == state.viewedUser?.userId
    val isGuestOwnLibrary = state.isGuest && isOwner
    val following = state.selectedTab == LibraryTab.FOLLOWING
    val loading = if (following) state.following.isLoading else state.videos.isLoading
    val error = if (following) state.following.error else state.videos.error
    val isEmpty = if (following) state.following.items.isEmpty() else state.videos.items.isEmpty()
    val hasMore = if (following) state.following.hasMore else state.videos.hasMore
    val selectedTabFocus = remember { FocusRequester() }
    val guestLoginFocus = remember { FocusRequester() }
    val returnFocus = rememberGridReturnFocus(overrideReturnKey, onOverrideReturnConsumed)
    val gridState = rememberLazyGridState()
    val itemKeys = remember(following, state.following.items, state.videos.items) {
        if (following) state.following.items.map { it.userId } else state.videos.items.map { it.videoId }
    }

    LaunchedEffect(focusSelectedTab, isGuestOwnLibrary, state.pageEntryId) {
        if (isGuestOwnLibrary) {
            withFrameNanos { runCatching { guestLoginFocus.requestFocus() } }
        } else if (focusSelectedTab && !returnFocus.hasTarget) {
            withFrameNanos { runCatching { selectedTabFocus.requestFocus() } }
        }
    }
    if (!isGuestOwnLibrary) {
        SyncGridReturnFocus(returnFocus, gridState, itemKeys)
        ObserveGridAutoPagination(
            gridState = gridState,
            pageEntryId = state.pageEntryId,
            sourceKey = "${state.viewedUser?.userId.orEmpty()}:${state.selectedTab.name}",
            itemCount = if (following) state.following.items.size else state.videos.items.size,
            nextCursor = if (following) state.following.nextCursor else state.videos.nextCursor,
            hasMore = hasMore,
            isLoading = loading,
            hasError = error != null,
            firstItemKey = if (following) {
                state.following.items.firstOrNull()?.userId
            } else {
                state.videos.items.firstOrNull()?.videoId
            },
            onLoadMore = onNext,
        )
    }

    BackHandler(state.hasPreviousPage || !isOwner, onBack = onNavigateBack)

    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = if (isDark) TvCinemaTokens.DarkCard else MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.75f)),
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                val isWideHeader = maxWidth >= 760.dp
                val profile = state.viewedUser

                val profileSummary: @Composable (Modifier) -> Unit = { summaryModifier ->
                    Row(
                        modifier = summaryModifier,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TvUserAvatar(
                            avatarUrls = profile?.avatarUrls.orEmpty(),
                            nickname = profile?.nickname.orEmpty(),
                            size = if (isWideHeader) 52.dp else 64.dp,
                            isHighlighted = true,
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = profile?.nickname.orEmpty(),
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier.clearAndSetSemantics {},
                                ) {
                                    Text(
                                        text = when {
                                            isGuestOwnLibrary -> "游客模式"
                                            isOwner -> "个人空间"
                                            else -> "创作者"
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                                    )
                                }
                            }

                            if (profile != null && profile.biography.isNotBlank()) {
                                Text(
                                    text = profile.biography,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = if (isWideHeader) 1 else 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            if (profile != null && !isGuestOwnLibrary) {
                                ProfileMetricsRow(profile = profile)
                            }

                            if (state.isLoadingProfile) {
                                Text(
                                    text = "正在更新作者资料…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                )
                            }
                        }
                    }
                }

                val actionButtons: @Composable (Modifier) -> Unit = { actionsModifier ->
                    FlowRow(
                        modifier = actionsModifier,
                        horizontalArrangement = Arrangement.spacedBy(
                            8.dp,
                            if (isWideHeader) Alignment.End else Alignment.Start,
                        ),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (state.hasPreviousPage) {
                            TvActionButton(
                                text = "返回来源",
                                leadingGlyph = "←",
                                onClick = onNavigateBack,
                            )
                        }
                        if (!isOwner && !state.isGuest) {
                            TvActionButton(
                                text = "我的主页",
                                onClick = onReturn,
                            )
                        }
                        if (!isGuestOwnLibrary) {
                            TvActionButton(
                                text = "刷新",
                                leadingGlyph = "↻",
                                onClick = { if (!loading && !state.isLoadingProfile) onRefresh() },
                            )
                        }
                        TvActionButton(
                            text = "设置",
                            leadingGlyph = "⚙",
                            onClick = onSettings,
                        )
                        if (state.isGuest) {
                            if (!isGuestOwnLibrary && onOpenLogin != null) {
                                TvActionButton(
                                    text = "登录账号",
                                    isPrimary = true,
                                    onClick = onOpenLogin,
                                )
                            }
                        } else {
                            TvActionButton(
                                text = "退出登录",
                                isDanger = true,
                                onClick = onSignOut,
                            )
                        }
                    }
                }

                if (isWideHeader) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        profileSummary(Modifier.weight(1f))
                        actionButtons(Modifier)
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        profileSummary(Modifier.fillMaxWidth())
                        actionButtons(Modifier.fillMaxWidth())
                    }
                }
            }
        }

        if (isGuestOwnLibrary) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = if (isDark) TvCinemaTokens.DarkCard else MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.75f)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(
                        text = "登录后查看个人主页",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "当前处于游客浏览模式，可随时刷推荐、搜索和浏览作者公开作品；登录后即可同步我的作品、喜欢、收藏、观看历史与关注列表",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (onOpenLogin != null) {
                            TvActionButton(
                                text = "登录",
                                isPrimary = true,
                                onClick = onOpenLogin,
                                modifier = Modifier.focusRequester(guestLoginFocus),
                            )
                        }
                        if (onStartPairing != null) {
                            TvActionButton(
                                text = "手机扫码登录",
                                onClick = onStartPairing,
                                modifier = if (onOpenLogin == null) Modifier.focusRequester(guestLoginFocus) else Modifier,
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
            return@Column
        }

        state.profileError?.let { TvErrorBanner(it) }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LibraryTab.entries.filter { isOwner || it == LibraryTab.PUBLISHED }.forEach { tab ->
                val isSelected = tab == state.selectedTab
                TvFilterPill(
                    text = tab.label,
                    selected = isSelected,
                    onClick = { onSelectTab(tab) },
                    modifier = if (isSelected) Modifier.focusRequester(selectedTabFocus) else Modifier,
                )
            }
        }

        if (loading) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
        }
        if (error != null) {
            TvErrorBanner(error.message(state.isGuest))
        }

        // Retain each tab's grid position while opening and closing the player.
        LazyVerticalGrid(
            columns = GridCells.Adaptive(if (following) 248.dp else 196.dp),
            state = gridState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (following) {
                items(state.following.items, key = { it.userId }) { user ->
                    FollowingUserCard(
                        user = user,
                        modifier = Modifier.restoreGridReturnFocus(returnFocus, user.userId),
                    ) {
                        returnFocus.recordActivation(user.userId)
                        onUser(user)
                    }
                }
            } else {
                items(state.videos.items, key = { it.videoId }) { video ->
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
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (isEmpty && !hasMore && !loading && error == null) {
                        TvStatusCard(
                            title = "暂无内容",
                            subtitle = if (following) "当前账号尚未关注创作者" else "该分类下暂无视频记录",
                        )
                    }
                    when {
                        loading && !isEmpty -> {
                            TvPaginationLoadingBar()
                        }
                        error != null || hasMore -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                TvActionButton(
                                    text = if (error != null) "重试加载" else "加载更多",
                                    isPrimary = error != null,
                                    onClick = { if (!loading) onNext() },
                                    modifier = Modifier.widthIn(min = 240.dp),
                                )
                            }
                        }
                        !isEmpty -> {
                            Text(
                                text = "已加载全部内容",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileMetricsRow(profile: UserProfile) {
    val likesText = formatCount(profile.receivedLikeCount)
    val followersText = formatCount(profile.followerCount)
    val followingText = formatCount(profile.followingCount)
    val summary = "获赞 $likesText    粉丝 $followersText    关注 $followingText"

    Row(
        modifier = Modifier.clearAndSetSemantics {
            contentDescription = summary
            set(SemanticsProperties.Text, listOf(AnnotatedString(summary)))
        },
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MetricCell(label = "获赞", value = likesText)
        MetricDivider()
        MetricCell(label = "粉丝", value = followersText)
        MetricDivider()
        MetricCell(label = "关注", value = followingText)
    }
}

@Composable
private fun MetricCell(label: String, value: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MetricDivider() {
    Box(
        Modifier
            .width(1.dp)
            .height(14.dp)
            .background(MaterialTheme.colorScheme.outline),
    )
}

internal fun PageLoadError.message(isGuest: Boolean = false): String = when (this) {
    PageLoadError.NETWORK -> "网络连接失败，可重试"
    PageLoadError.LOGIN_REQUIRED -> if (isGuest) "该内容需登录后查看，可在导航菜单中选择登录" else "登录已失效，请重新登录"
    PageLoadError.INVALID_RESPONSE -> "服务返回了无法识别的数据，可重试"
    PageLoadError.SERVICE -> "服务暂时无法提供数据，可重试"
    PageLoadError.VERIFICATION_REQUIRED -> "当前搜索触发平台安全验证，请在浏览器完成验证后更新登录状态或稍后重试"
}
