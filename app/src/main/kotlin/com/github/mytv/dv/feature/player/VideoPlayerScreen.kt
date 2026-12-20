package com.github.mytv.dv.feature.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Precision
import com.github.mytv.dv.domain.danmaku.DanmakuPlaybackSession
import com.github.mytv.dv.domain.model.VideoItem
import com.github.mytv.dv.domain.playback.DecoderStrategy
import com.github.mytv.dv.domain.playback.PlaybackUrlSelector
import com.github.mytv.dv.feature.common.TvCinemaTokens
import com.github.mytv.dv.feature.settings.PlaybackSettings
import com.github.mytv.dv.playback.DecoderCapabilityChecker
import com.github.mytv.dv.playback.DeviceMemoryPolicy
import com.github.mytv.dv.playback.MediaCache
import com.github.mytv.dv.playback.MediaTypeResolver
import kotlinx.coroutines.delay

private const val INITIAL_OVERLAY_HIDE_MILLIS = 2_800L
private const val RESUMED_OVERLAY_HIDE_MILLIS = 2_500L
private const val ACTION_BANNER_DURATION_MILLIS = 1_800L
private const val COVER_PREWARM_DELAY_MILLIS = 250L
private const val LOW_MEM_COVER_PREWARM_DELAY_MILLIS = 2_800L
internal val PLAYER_COVER_TARGET_SIZE = 960 to 540

@UnstableApi
@Composable
internal fun VideoPlayerScreen(
    items: List<VideoItem>,
    selectedVideoId: String,
    settings: PlaybackSettings,
    cache: MediaCache,
    onClose: () -> Unit,
    onAdjacent: (Int) -> Unit,
    onSettings: () -> Unit,
    onDetails: () -> Unit,
    createDanmakuSession: (String) -> DanmakuPlaybackSession? = { null },
    resumeCheckpoint: PlaybackCheckpoint? = null,
    onCheckpoint: (PlaybackCheckpoint) -> Unit = {},
    onSaveProgress: (mediaId: String, positionMillis: Long, durationMillis: Long, hasEnded: Boolean) -> Unit = { _, _, _, _ -> },
    isAutoResumedFromHistory: Boolean = false,
    hasMoreVideos: Boolean = true,
    onOpenNavigation: (() -> Unit)? = null,
    onRefreshPlaybackUrl: (suspend (String) -> String?)? = null,
    isExternalOverlayOpen: Boolean = false,
    isWaitingForNextVideo: Boolean = false,
    onToggleDetails: (() -> Unit)? = null,
    onDoubleTapLike: ((VideoItem) -> Unit)? = null,
    onLongPressToggleCollect: ((VideoItem) -> Boolean)? = null,
    interactionError: String? = null,
    onDismissInteractionError: () -> Unit = {},
    allowBackClose: Boolean = true,
    onExitApp: (() -> Unit)? = null,
    externalDanmakuRetryTrigger: Int = 0,
    onDanmakuErrorChanged: (Boolean) -> Unit = {},
) {
    val danmakuSession = remember(selectedVideoId) { createDanmakuSession(selectedVideoId) }
    val selector = remember { PlaybackUrlSelector() }
    val selectedIndex = remember(items, selectedVideoId) {
        items.indexOfFirst { it.videoId == selectedVideoId }
    }
    val selected = if (selectedIndex >= 0) items[selectedIndex] else null
    val currentSelected by rememberUpdatedState(selected)
    val currentDoubleTapLike by rememberUpdatedState(onDoubleTapLike)
    val currentLongPressCollect by rememberUpdatedState(onLongPressToggleCollect)
    val currentDismissInteractionError by rememberUpdatedState(onDismissInteractionError)

    var heartBurstTick by remember(selectedVideoId) { mutableIntStateOf(0) }
    var actionBannerTick by remember(selectedVideoId) { mutableIntStateOf(0) }
    var actionBanner by remember(selectedVideoId) { mutableStateOf<PlayerActionBanner?>(null) }
    var wakeOverlayTick by remember(selectedVideoId) { mutableIntStateOf(0) }
    var hasShownResumeToast by rememberSaveable(selectedVideoId) { mutableStateOf(false) }

    LaunchedEffect(selectedVideoId, isAutoResumedFromHistory) {
        if (
            !hasShownResumeToast &&
            isAutoResumedFromHistory &&
            resumeCheckpoint != null &&
            resumeCheckpoint.mediaId == selectedVideoId &&
            resumeCheckpoint.positionMillis >= VideoResumePolicy.MIN_RESUME_POSITION_MILLIS
        ) {
            hasShownResumeToast = true
            actionBanner = PlayerActionBanner(
                text = "已从 ${RemoteSeekMath.formatClock(resumeCheckpoint.positionMillis)} 继续播放",
                accentColor = TvCinemaTokens.IceCyan,
                glyph = "↻",
            )
            actionBannerTick++
        }
    }

    LaunchedEffect(actionBannerTick, selectedVideoId) {
        if (actionBannerTick <= 0) return@LaunchedEffect
        delay(ACTION_BANNER_DURATION_MILLIS)
        actionBanner = null
    }

    LaunchedEffect(interactionError) {
        val message = interactionError?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        actionBanner = PlayerActionBanner(
            text = message,
            accentColor = TvCinemaTokens.CoralRed,
            glyph = "!",
        )
        actionBannerTick++
        wakeOverlayTick++
        delay(ACTION_BANNER_DURATION_MILLIS)
        currentDismissInteractionError()
    }

    val supportsHardwareHevc = remember { DecoderCapabilityChecker.supportsHardwareHevc() }
    val hardwareVideoLimits = remember { DecoderCapabilityChecker.inspectHardwareVideoLimits() }
    val playbackPlan = remember(selected, settings.quality, settings.decoderStrategy, supportsHardwareHevc, hardwareVideoLimits) {
        selector.selectPlaybackPlan(
            item = selected,
            quality = settings.quality,
            strategy = settings.decoderStrategy,
            deviceSupportsHardwareHevc = supportsHardwareHevc,
            hardwareVideoLimits = hardwareVideoLimits,
        )
    }
    val playbackUrls = remember(playbackPlan) { playbackPlan.map { it.url } }
    val candidateCodecs = remember(playbackPlan) { playbackPlan.associate { it.url to it.codec } }
    val candidateDimensions = remember(playbackPlan) { playbackPlan.associate { it.url to (it.width to it.height) } }
    val url = playbackUrls.firstOrNull()
    val fallbackUrls = remember(playbackUrls) { playbackUrls.drop(1) }
    val emptyUrlMessage = remember(selected, playbackUrls, settings.decoderStrategy) {
        when {
            selected?.video == null || playbackUrls.isNotEmpty() -> null
            settings.decoderStrategy == DecoderStrategy.FORCE_H264 ->
                "当前视频仅提供 HEVC 流，请在播放设置切换为「智能选择」"
            settings.decoderStrategy == DecoderStrategy.FORCE_HEVC ->
                "当前视频未提供 HEVC 流，请在播放设置切换为「智能选择」"
            else -> null
        }
    }
    val preloadUrls = remember(
        items,
        selectedIndex,
        settings.preloadCount,
        settings.quality,
        settings.decoderStrategy,
        supportsHardwareHevc,
        hardwareVideoLimits,
    ) {
        if (selectedIndex < 0 || settings.preloadCount <= 0) {
            emptyList()
        } else {
            items.drop(selectedIndex + 1)
                .take(settings.preloadCount)
                .mapNotNull {
                    selector.selectPlaybackUrls(
                        item = it,
                        quality = settings.quality,
                        strategy = settings.decoderStrategy,
                        deviceSupportsHardwareHevc = supportsHardwareHevc,
                        hardwareVideoLimits = hardwareVideoLimits,
                    ).firstOrNull()
                }
        }
    }
    val context = LocalContext.current
    val memoryTier = remember(context) { DeviceMemoryPolicy.resolveTier(context) }
    val (maxPastQueue, maxAheadQueue) = remember(memoryTier) {
        DeviceMemoryPolicy.resolvePlaylistWindowBounds(memoryTier)
    }
    val coverPrewarmCount = remember(memoryTier) {
        DeviceMemoryPolicy.resolveCoverPrewarmCount(memoryTier)
    }
    val coverTargetSizePx = remember(memoryTier) {
        DeviceMemoryPolicy.resolveCoverTargetSizePx(memoryTier)
    }
    val currentCoverUrls = remember(selected) { selected?.video?.coverUrls.orEmpty() }
    val adjacentQueue = remember(
        items,
        selectedIndex,
        selectedVideoId,
        url,
        settings.quality,
        settings.decoderStrategy,
        supportsHardwareHevc,
        hardwareVideoLimits,
        maxPastQueue,
        maxAheadQueue,
    ) {
        val currentUrl = url?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
            ?: return@remember emptyList()
        val currentMime = MediaTypeResolver.inferFromUri(currentUrl.toUri())?.mimeType
        PlaybackPlaylistPlanner.buildAdjacentWindow(
            items = items,
            selectedIndex = selectedIndex,
            activeMediaId = selectedVideoId,
            activeUrl = currentUrl,
            activeMimeType = currentMime,
            maxPastItems = maxPastQueue,
            maxAheadItems = maxAheadQueue,
        ) { neighbor ->
            val neighborUrl = selector.selectPlaybackUrls(
                item = neighbor,
                quality = settings.quality,
                strategy = settings.decoderStrategy,
                deviceSupportsHardwareHevc = supportsHardwareHevc,
                hardwareVideoLimits = hardwareVideoLimits,
            ).firstOrNull()?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                ?: return@buildAdjacentWindow null
            val resolved = MediaTypeResolver.inferFromUri(neighborUrl.toUri()) ?: return@buildAdjacentWindow null
            QueuedMediaItem(
                mediaId = neighbor.videoId,
                url = neighborUrl,
                mimeType = resolved.mimeType,
            )
        }.items
    }
    LaunchedEffect(items, selectedIndex, context, memoryTier, coverPrewarmCount, coverTargetSizePx) {
        if (selectedIndex < 0 || coverPrewarmCount <= 0) return@LaunchedEffect
        val prewarmDelayMs = if (memoryTier == DeviceMemoryPolicy.MemoryTier.LOW) {
            LOW_MEM_COVER_PREWARM_DELAY_MILLIS
        } else {
            COVER_PREWARM_DELAY_MILLIS
        }
        delay(prewarmDelayMs)
        val imageLoader = context.imageLoader
        items.drop(selectedIndex + 1).take(coverPrewarmCount).forEach { neighbor ->
            val coverUrl = neighbor.video?.coverUrls?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEach
            imageLoader.enqueue(
                ImageRequest.Builder(context)
                    .data(coverUrl)
                    .size(coverTargetSizePx.first, coverTargetSizePx.second)
                    .precision(Precision.INEXACT)
                    .build(),
            )
        }
    }
    val refreshCurrentUrl: (suspend () -> String?)? = remember(selectedVideoId, onRefreshPlaybackUrl) {
        onRefreshPlaybackUrl?.let { refresh -> { refresh(selectedVideoId) } }
    }

    val doubleConfirmCallback: (() -> Unit)? = if (onDoubleTapLike != null) {
        {
            val target = currentSelected
            if (target != null) {
                currentDoubleTapLike?.invoke(target)
                heartBurstTick++
                actionBanner = PlayerActionBanner(
                    text = "已点赞",
                    accentColor = DouyinWebColors.LikeRed,
                    glyph = "♥",
                )
                actionBannerTick++
                wakeOverlayTick++
            }
        }
    } else {
        null
    }

    val longConfirmCallback: (() -> Unit)? = if (onLongPressToggleCollect != null) {
        {
            val target = currentSelected
            val handler = currentLongPressCollect
            if (target != null && handler != null) {
                val nowCollected = handler(target)
                actionBanner = if (nowCollected) {
                    PlayerActionBanner(
                        text = "已加入收藏",
                        accentColor = DouyinWebColors.CollectGold,
                        glyph = "★",
                    )
                } else {
                    PlayerActionBanner(
                        text = "已取消收藏",
                        accentColor = Color.White,
                        glyph = "☆",
                    )
                }
                actionBannerTick++
                wakeOverlayTick++
            }
        }
    } else {
        null
    }

    val handleAdjacent: (Int) -> Unit = { offset ->
        val hint = resolveAdjacentBoundaryHint(
            selectedIndex = selectedIndex,
            itemCount = items.size,
            offset = offset,
            hasMore = hasMoreVideos,
            isWaitingForNext = isWaitingForNextVideo,
            noun = "条视频",
        )
        if (hint != null) {
            actionBanner = PlayerActionBanner(
                text = hint,
                accentColor = DouyinWebColors.TopicGold,
                glyph = if (offset < 0) "↑" else "↓",
            )
            actionBannerTick++
            wakeOverlayTick++
        }
        onAdjacent(offset)
    }

    MediaPlaybackScreen(
        mediaId = selectedVideoId,
        url = url,
        title = selected?.description.orEmpty(),
        cache = cache,
        preloadUrls = preloadUrls,
        playbackSpeed = settings.playbackSpeed,
        onClose = onClose,
        onAdjacent = handleAdjacent,
        onSettings = onSettings,
        onDetails = onDetails,
        danmakuSession = danmakuSession,
        danmakuSettings = settings.danmaku,
        resumeCheckpoint = resumeCheckpoint,
        onCheckpoint = onCheckpoint,
        onSaveProgress = onSaveProgress,
        fallbackUrls = fallbackUrls,
        onOpenNavigation = onOpenNavigation,
        onRefreshUrl = refreshCurrentUrl,
        preloadQuality = settings.quality,
        isExternalOverlayOpen = isExternalOverlayOpen,
        isWaitingForNextVideo = isWaitingForNextVideo,
        onMenuKeyOverride = onToggleDetails ?: onDetails,
        onDoubleConfirm = doubleConfirmCallback,
        onLongConfirm = longConfirmCallback,
        showControllerOnConfirm = false,
        decoderStrategy = settings.decoderStrategy,
        candidateCodecs = candidateCodecs,
        candidateDimensions = candidateDimensions,
        hardwareVideoLimits = hardwareVideoLimits,
        deviceSupportsHardwareHevc = supportsHardwareHevc,
        emptyUrlMessage = emptyUrlMessage,
        coverUrls = currentCoverUrls,
        coverTargetSizePx = coverTargetSizePx,
        adjacentQueue = adjacentQueue,
        allowBackClose = allowBackClose,
        onExitApp = onExitApp,
        externalDanmakuRetryTrigger = externalDanmakuRetryTrigger,
        onDanmakuErrorChanged = onDanmakuErrorChanged,
        overlayContent = { overlayState ->
            var isOverlayVisible by remember(selectedVideoId) { mutableStateOf(true) }
            var hadPaused by remember(selectedVideoId) { mutableStateOf(false) }

            LaunchedEffect(
                selectedVideoId,
                overlayState.isPaused,
                overlayState.isDialogOrErrorOpen,
                wakeOverlayTick,
            ) {
                when {
                    overlayState.isDialogOrErrorOpen -> {
                        isOverlayVisible = false
                    }
                    overlayState.isPaused -> {
                        hadPaused = true
                        isOverlayVisible = true
                    }
                    else -> {
                        isOverlayVisible = true
                        val hideDelay = if (hadPaused || wakeOverlayTick > 0) {
                            RESUMED_OVERLAY_HIDE_MILLIS
                        } else {
                            INITIAL_OVERLAY_HIDE_MILLIS
                        }
                        delay(hideDelay)
                        isOverlayVisible = false
                    }
                }
            }

            DouyinPlayerClockBadge(
                visible = settings.showPlayerClock && !overlayState.isDialogOrErrorOpen,
            )
            DouyinCenterPlayTriangle(
                visible = overlayState.isPaused && !overlayState.isDialogOrErrorOpen && !overlayState.isSeeking,
            )
            DouyinVideoImmersiveOverlay(
                video = selected,
                visible = isOverlayVisible && !overlayState.isDialogOrErrorOpen && !overlayState.isSeeking,
            )
            DouyinImmersiveProgressBar(
                mediaId = selectedVideoId,
                visible = (isOverlayVisible || overlayState.isPaused) && !overlayState.isDialogOrErrorOpen && !overlayState.isSeeking,
                isPaused = overlayState.isPaused,
                readProgressSnapshot = overlayState.readProgressSnapshot,
            )
            DouyinDoubleTapHeartBurst(burstTick = heartBurstTick)
            DouyinActionToastPill(
                banner = if (overlayState.isDialogOrErrorOpen) null else actionBanner,
            )
        },
    )
}
