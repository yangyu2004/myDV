package com.github.mytv.dv.feature.browser

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import com.github.mytv.dv.feature.common.TvActionButton
import com.github.mytv.dv.feature.common.TvBrandBadge
import com.github.mytv.dv.feature.common.TvCinemaTokens
import com.github.mytv.dv.feature.common.TvModalDialog
import com.github.mytv.dv.feature.common.TvUserAvatar
import com.github.mytv.dv.feature.input.RemoteKeyBindings
import com.github.mytv.dv.feature.library.LibraryScreen
import com.github.mytv.dv.feature.navigation.ConfirmExitBackHandler
import com.github.mytv.dv.feature.navigation.NavigationDrawerDialog
import com.github.mytv.dv.feature.player.LivePlayerScreen
import com.github.mytv.dv.feature.player.PlaybackCheckpoint
import com.github.mytv.dv.feature.player.VideoPlayerScreen
import com.github.mytv.dv.feature.settings.PlaybackSettings
import com.github.mytv.dv.playback.MediaCache

/** Authenticated destinations share the ViewModel's retained page identities within a session generation. */
@UnstableApi
@Composable
internal fun BrowserContent(
    model: BrowserViewModel,
    state: BrowserUiState,
    settings: PlaybackSettings,
    cache: MediaCache,
    onSettings: () -> Unit,
    onSearch: () -> Unit,
    isExternalDialogVisible: Boolean = false,
    onExit: () -> Unit = {},
    onAbout: () -> Unit = {},
) {
    key(state.currentUser?.userId, state.navigationSessionId) {
        AccountBrowserContent(model, state, settings, cache, onSettings, onSearch, isExternalDialogVisible, onExit, onAbout)
    }
}

@UnstableApi
@Composable
private fun AccountBrowserContent(
    model: BrowserViewModel,
    state: BrowserUiState,
    settings: PlaybackSettings,
    cache: MediaCache,
    onSettings: () -> Unit,
    onSearch: () -> Unit,
    isExternalDialogVisible: Boolean,
    onExit: () -> Unit,
    onAbout: () -> Unit,
) {
    var isNavigationVisible by rememberSaveable { mutableStateOf(false) }
    val navigationButton = remember { FocusRequester() }
    val restoringCancelButton = remember { FocusRequester() }
    var shouldRestoreNavigationFocus by remember { mutableStateOf(false) }
    var hasBrowseFocus by remember { mutableStateOf(false) }
    var hasGridChildFocus by remember { mutableStateOf(false) }
    var menuKeyPressed by remember { mutableStateOf(false) }
    val isPlaying = state.playingVideoId != null || state.playingLiveRoom != null

    var previousPageEntryId by remember { mutableLongStateOf(state.pageEntryId) }
    var previousSection by remember { mutableStateOf(state.section) }
    var previousViewedUserId by remember { mutableStateOf(state.viewedUser?.userId) }
    var previousTab by remember { mutableStateOf(state.selectedTab) }
    val isTabSwitch = state.pageEntryId != previousPageEntryId &&
        state.section == BrowserSection.LIBRARY &&
        previousSection == BrowserSection.LIBRARY &&
        state.viewedUser?.userId == previousViewedUserId &&
        state.selectedTab != previousTab
    LaunchedEffect(state.pageEntryId, state.section, state.viewedUser?.userId, state.selectedTab) {
        previousPageEntryId = state.pageEntryId
        previousSection = state.section
        previousViewedUserId = state.viewedUser?.userId
        previousTab = state.selectedTab
    }

    LaunchedEffect(isPlaying, isNavigationVisible, isExternalDialogVisible, state.isDetailVisible, state.restorationError) {
        if (isPlaying || isNavigationVisible || isExternalDialogVisible || state.isDetailVisible || state.restorationError != null) {
            menuKeyPressed = false
        }
    }

    ConfirmExitBackHandler(
        state.currentUser != null &&
            state.section == BrowserSection.RECOMMENDED &&
            !state.hasPreviousPage &&
            !isPlaying &&
            !state.isRestoringPage &&
            state.restorationError == null &&
            !state.isDetailVisible &&
            !isNavigationVisible &&
            !isExternalDialogVisible,
        onExit,
    )

    LaunchedEffect(
        isNavigationVisible,
        isPlaying,
        isExternalDialogVisible,
        state.pageEntryId,
        state.isRestoringPage,
        state.restorationError,
        state.isDetailVisible,
    ) {
        if (state.isRestoringPage && !isNavigationVisible && !isExternalDialogVisible) {
            withFrameNanos { runCatching { restoringCancelButton.requestFocus() } }
        } else if (
            !isNavigationVisible &&
            !isPlaying &&
            !isExternalDialogVisible &&
            !state.isRestoringPage &&
            state.restorationError == null &&
            !state.isDetailVisible
        ) {
            withFrameNanos { }
            if (shouldRestoreNavigationFocus) {
                if (!hasGridChildFocus) {
                    runCatching { navigationButton.requestFocus() }
                }
                shouldRestoreNavigationFocus = false
            } else if (!hasBrowseFocus && !isTabSwitch) {
                runCatching { navigationButton.requestFocus() }
            }
        }
    }

    BackHandler(state.isRestoringPage, model::dismissPageRestoration)
    val savedScreens = rememberSaveableStateHolder()
    val playbackCheckpoints = rememberSaveable(
        saver = listSaver<MutableMap<Long, PlaybackCheckpoint>, Any>(
            save = { checkpoints ->
                checkpoints.flatMap { (pageId, value) -> listOf(pageId, value.mediaId, value.positionMillis, value.shouldPlay) }
            },
            restore = { values ->
                values.chunked(4).associate {
                    (it[0] as Long) to PlaybackCheckpoint(it[1] as String, it[2] as Long, it[3] as Boolean)
                }.toMutableMap()
            },
        ),
    ) { mutableMapOf() }
    val lastPlayedItemByPage = rememberSaveable(
        saver = listSaver<MutableMap<Long, String>, Any>(
            save = { entries -> entries.flatMap { (pageId, mediaId) -> listOf(pageId, mediaId) } },
            restore = { values ->
                values.chunked(2).associate { (it[0] as Long) to (it[1] as String) }.toMutableMap()
            },
        ),
    ) { mutableMapOf() }
    val savedPageIds = rememberSaveable(
        saver = listSaver<MutableSet<Long>, Long>(
            save = { it.toList() },
            restore = { it.toMutableSet() },
        ),
    ) { mutableSetOf() }

    val activeMediaId = state.playingVideoId ?: state.playingLiveRoom?.roomId
    if (activeMediaId != null && state.pageEntryId != 0L) {
        lastPlayedItemByPage[state.pageEntryId] = activeMediaId
    }

    LaunchedEffect(state.retainedPageIds) {
        (savedPageIds - state.retainedPageIds).forEach {
            savedScreens.removeState(it)
            savedPageIds.remove(it)
        }
        savedPageIds.addAll(state.retainedPageIds)
        playbackCheckpoints.keys.retainAll(state.retainedPageIds)
        lastPlayedItemByPage.keys.retainAll(state.retainedPageIds)
    }

    Box(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { keyEvent ->
                val native = keyEvent.nativeKeyEvent
                if (
                    !isPlaying &&
                    !isNavigationVisible &&
                    !isExternalDialogVisible &&
                    !state.isDetailVisible &&
                    state.restorationError == null &&
                    RemoteKeyBindings.isMenu(native.keyCode)
                ) {
                    when (native.action) {
                        KeyEvent.ACTION_DOWN -> {
                            if (native.repeatCount == 0) menuKeyPressed = true
                            true
                        }
                        KeyEvent.ACTION_UP -> {
                            val shouldOpen = menuKeyPressed && !native.isCanceled
                            menuKeyPressed = false
                            if (shouldOpen) isNavigationVisible = true
                            true
                        }
                        else -> false
                    }
                } else {
                    false
                }
            },
    ) {
        val currentPageId = state.pageEntryId
        when {
            state.isRestoringPage || state.restorationError != null -> Box(
                Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (state.isRestoringPage) {
                    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                    Surface(
                        modifier = Modifier.widthIn(max = 460.dp),
                        shape = RoundedCornerShape(24.dp),
                        color = if (isDark) TvCinemaTokens.DarkCard else MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        shadowElevation = 12.dp,
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 32.dp, vertical = 28.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(36.dp),
                                color = MaterialTheme.colorScheme.primary,
                                strokeWidth = 3.dp,
                            )
                            Text(
                                text = "正在恢复页面",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "正在重新同步浏览位置与播放进度…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                            TvActionButton(
                                text = "返回已加载列表",
                                onClick = model::dismissPageRestoration,
                                modifier = Modifier.focusRequester(restoringCancelButton),
                            )
                        }
                    }
                }
                // Do not mount an empty grid under the error dialog: it would consume
                // and overwrite the saved source scroll/focus before a retry succeeds.
            }
            state.playingLiveRoom != null -> LivePlayerScreen(
                state.playingLiveRoom,
                cache,
                {
                    playbackCheckpoints.remove(currentPageId)
                    model.closePlayer()
                },
                quality = settings.quality,
                onAdjacent = model::playAdjacentLiveRoom,
                onSettings = onSettings,
                onOpenNavigation = { isNavigationVisible = true },
                isExternalOverlayOpen = isNavigationVisible || isExternalDialogVisible || state.isDetailVisible,
                decoderStrategy = settings.decoderStrategy,
            )
            state.playingVideoId != null -> VideoPlayerScreen(
                state.videos.items,
                state.playingVideoId,
                settings,
                cache,
                {
                    playbackCheckpoints.remove(currentPageId)
                    model.closePlayer()
                },
                { offset ->
                    playbackCheckpoints.remove(currentPageId)
                    model.playAdjacentVideo(offset)
                },
                onSettings = onSettings,
                onDetails = model::showVideoDetail,
                createDanmakuSession = model::createDanmakuSession,
                resumeCheckpoint = playbackCheckpoints[currentPageId],
                onCheckpoint = { checkpoint ->
                    if (model.hasRetainedPlayback(currentPageId, checkpoint.mediaId)) {
                        playbackCheckpoints[currentPageId] = checkpoint
                    } else {
                        playbackCheckpoints.remove(currentPageId)
                    }
                },
                onOpenNavigation = { isNavigationVisible = true },
                onRefreshPlaybackUrl = model::refreshVideoPlaybackUrl,
                isExternalOverlayOpen = isNavigationVisible || isExternalDialogVisible || state.isDetailVisible,
                isWaitingForNextVideo = state.isWaitingForNextVideo,
                onToggleDetails = model::toggleVideoDetail,
                interactionError = state.interactionError,
                onDismissInteractionError = model::dismissInteractionError,
            )
            else -> Column(
                Modifier
                    .fillMaxSize()
                    .onFocusChanged { hasBrowseFocus = it.hasFocus },
            ) {
                BackHandler(state.hasPreviousPage || state.section != BrowserSection.RECOMMENDED, model::navigateBack)
                BrowserTopBar(
                    state = state,
                    navigationButton = navigationButton,
                    onOpenDrawer = {
                        shouldRestoreNavigationFocus = true
                        isNavigationVisible = true
                    },
                    onOpenLibrary = {
                        playbackCheckpoints.remove(currentPageId)
                        model.returnToCurrentUser()
                    },
                    onSearch = onSearch,
                    onSettings = onSettings,
                )
                Box(
                    Modifier
                        .weight(1f)
                        .onFocusChanged { hasGridChildFocus = it.hasFocus },
                ) {
                    savedScreens.SaveableStateProvider(currentPageId) {
                        val overrideReturnKey = lastPlayedItemByPage[currentPageId]
                        val consumeOverride = {
                            lastPlayedItemByPage.remove(currentPageId)
                            Unit
                        }
                        if (state.section == BrowserSection.LIBRARY) {
                            LibraryScreen(
                                state,
                                model::selectTab,
                                { video ->
                                    playbackCheckpoints.remove(currentPageId)
                                    lastPlayedItemByPage[currentPageId] = video.videoId
                                    model.playVideo(video)
                                },
                                model::openUser,
                                model::returnToCurrentUser,
                                model::loadNextPage,
                                model::refresh,
                                onSettings = onSettings,
                                onSignOut = model::signOut,
                                onNavigateBack = model::navigateBack,
                                overrideReturnKey = overrideReturnKey,
                                onOverrideReturnConsumed = consumeOverride,
                                focusSelectedTab = isTabSwitch,
                            )
                        } else {
                            DiscoveryScreen(
                                state,
                                onSearch = onSearch,
                                onSearchTerm = model::search,
                                onPlay = { video ->
                                    playbackCheckpoints.remove(currentPageId)
                                    lastPlayedItemByPage[currentPageId] = video.videoId
                                    model.playVideo(video)
                                },
                                onLiveRoom = { room ->
                                    lastPlayedItemByPage[currentPageId] = room.roomId
                                    model.playLiveRoom(room)
                                },
                                onNext = model::loadNextPage,
                                onRefresh = model::refresh,
                                onSearchLanding = model::showSearchLanding,
                                overrideReturnKey = overrideReturnKey,
                                onOverrideReturnConsumed = consumeOverride,
                            )
                        }
                    }
                }
            }
        }
    }

    if (state.restorationError != null) {
        TvModalDialog(
            title = "页面恢复",
            onDismissRequest = model::dismissPageRestoration,
            confirmButton = {
                TvActionButton(
                    text = "重试",
                    isPrimary = true,
                    onClick = model::retryPageRestoration,
                )
            },
            dismissButton = {
                TvActionButton(
                    text = "返回已加载列表",
                    onClick = model::dismissPageRestoration,
                )
            },
        ) {
            Text(
                text = state.restorationError,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
    if (isNavigationVisible) {
        NavigationDrawerDialog(
            state.section,
            onSelect = { section ->
                playbackCheckpoints.remove(state.pageEntryId)
                shouldRestoreNavigationFocus = true
                isNavigationVisible = false
                model.selectSection(section)
            },
            onSettings = { isNavigationVisible = false; onSettings() },
            onDismiss = { isNavigationVisible = false },
            onAbout = { isNavigationVisible = false; onAbout() },
        )
    }
}

@Composable
private fun BrowserTopBar(
    state: BrowserUiState,
    navigationButton: FocusRequester,
    onOpenDrawer: () -> Unit,
    onOpenLibrary: () -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    var isChannelFocused by remember { mutableStateOf(false) }
    var isUserFocused by remember { mutableStateOf(false) }
    val channelScale by animateFloatAsState(
        targetValue = if (isChannelFocused) 1.04f else 1f,
        animationSpec = tween(durationMillis = 140),
        label = "topBarChannelScale",
    )
    val userScale by animateFloatAsState(
        targetValue = if (isUserFocused) 1.04f else 1f,
        animationSpec = tween(durationMillis = 140),
        label = "topBarUserScale",
    )
    val channelHint = when (state.section) {
        BrowserSection.RECOMMENDED -> "影院精选流"
        BrowserSection.SEARCH -> "全站热搜探索"
        BrowserSection.LIVE -> "实时开播大厅"
        BrowserSection.LIBRARY -> "创作者与收藏"
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isDark) Color(0xFF10141D) else MaterialTheme.colorScheme.surface),
    ) {
        val isWideTvHeader = maxWidth >= 680.dp
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isWideTvHeader) {
                    TvBrandBadge()
                }
                TvActionButton(
                    text = "导航菜单",
                    leadingGlyph = if (isWideTvHeader) "☰" else null,
                    onClick = onOpenDrawer,
                    modifier = Modifier.focusRequester(navigationButton),
                )
                val channelDescription = "切换频道，当前${state.section.label}"
                Surface(
                    onClick = onOpenDrawer,
                    modifier = Modifier
                        .onFocusChanged { isChannelFocused = it.isFocused }
                        .graphicsLayer {
                            scaleX = channelScale
                            scaleY = channelScale
                        }
                        .semantics { contentDescription = channelDescription },
                    shape = CircleShape,
                    color = when {
                        isChannelFocused -> if (isDark) TvCinemaTokens.DarkFocused else MaterialTheme.colorScheme.primaryContainer
                        isDark -> Color(0xFF171C28)
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    },
                    border = if (isChannelFocused) {
                        BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary)
                    } else {
                        BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                    },
                    shadowElevation = if (isChannelFocused) 6.dp else 0.dp,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = state.section.label,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                        if (isWideTvHeader) {
                            Text(
                                text = "· $channelHint",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                val currentUser = state.currentUser
                if (isWideTvHeader && currentUser != null && state.section != BrowserSection.LIBRARY) {
                    val nicknameLabel = currentUser.nickname.ifBlank { "已登录" }
                    Surface(
                        onClick = onOpenLibrary,
                        shape = CircleShape,
                        color = when {
                            isUserFocused -> if (isDark) TvCinemaTokens.DarkFocused else MaterialTheme.colorScheme.primaryContainer
                            isDark -> Color(0xFF171C28)
                            else -> MaterialTheme.colorScheme.surfaceVariant
                        },
                        border = if (isUserFocused) {
                            BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary)
                        } else {
                            BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f))
                        },
                        shadowElevation = if (isUserFocused) 6.dp else 0.dp,
                        modifier = Modifier
                            .onFocusChanged { isUserFocused = it.isFocused }
                            .graphicsLayer {
                                scaleX = userScale
                                scaleY = userScale
                            }
                            .semantics { contentDescription = "个人中心：$nicknameLabel" },
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 6.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TvUserAvatar(
                                avatarUrls = currentUser.avatarUrls,
                                nickname = currentUser.nickname,
                                size = 26.dp,
                                isHighlighted = isUserFocused,
                            )
                            Text(
                                text = nicknameLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isUserFocused) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .widthIn(max = 120.dp)
                                    .clearAndSetSemantics {},
                            )
                        }
                    }
                }
                if (isWideTvHeader) {
                    TvActionButton(
                        text = "快捷搜索",
                        leadingGlyph = "⌕",
                        onClick = onSearch,
                    )
                }
                TvActionButton(
                    text = "播放设置",
                    leadingGlyph = if (isWideTvHeader) "⚙" else null,
                    onClick = onSettings,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                TvCinemaTokens.CoralRed.copy(alpha = 0.45f),
                                TvCinemaTokens.IceCyan.copy(alpha = 0.35f),
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.3f),
                            ),
                        ),
                    ),
            )
        }
    }
}
