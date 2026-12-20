package com.github.mytv.dv.feature.player

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.github.mytv.dv.app.MyDvApplication
import com.github.mytv.dv.domain.danmaku.DanmakuPlaybackSession
import com.github.mytv.dv.domain.danmaku.DanmakuSettings
import com.github.mytv.dv.domain.playback.DecoderStrategy
import com.github.mytv.dv.domain.playback.HardwareVideoLimits
import com.github.mytv.dv.domain.playback.StreamCodec
import com.github.mytv.dv.domain.playback.VideoQuality
import com.github.mytv.dv.feature.common.FallbackAsyncImage
import com.github.mytv.dv.feature.common.TvPaginationLoadingBar
import com.github.mytv.dv.playback.DecoderCapabilityChecker
import com.github.mytv.dv.playback.DeviceMemoryPolicy
import com.github.mytv.dv.playback.MediaCache
import com.github.mytv.dv.playback.MediaTypeResolver
import com.github.mytv.dv.playback.OversizeHardwareEvent
import com.github.mytv.dv.playback.SafeVideoRenderersFactory
import com.github.mytv.dv.playback.VideoPreloader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

internal val NoOpAdjacent: (Int) -> Unit = {}

internal data class OverlayProgressSnapshot(
    val positionMillis: Long,
    val durationMillis: Long,
    val bufferedMillis: Long,
) {
    companion object {
        val EMPTY = OverlayProgressSnapshot(0L, 0L, 0L)
    }
}

internal data class PlaybackOverlayState(
    val isPaused: Boolean,
    val interactionTick: Int,
    val isDialogOrErrorOpen: Boolean,
    val isSeeking: Boolean = false,
    val isBuffering: Boolean = false,
    val readProgressSnapshot: () -> OverlayProgressSnapshot = { OverlayProgressSnapshot.EMPTY },
)

private val RANGE_REJECTED_HTTP_CODES = setOf(400, 403, 405, 416, 501)

// 250 ms starts VOD rapidly when hitting SimpleCache or PreloadMediaSource (which already
// holds 1.5s+ of demuxed samples), while live streams keep a 700 ms cushion against jitter
// and 4_000 ms after rebuffer avoids repeating micro-stalls.
internal const val VOD_BUFFER_FOR_PLAYBACK_MS = 250
internal const val LIVE_BUFFER_FOR_PLAYBACK_MS = 700
internal fun resolveBufferForPlaybackMs(isLive: Boolean): Int =
    if (isLive) LIVE_BUFFER_FOR_PLAYBACK_MS else VOD_BUFFER_FOR_PLAYBACK_MS
private const val PLAYER_BUFFER_AFTER_REBUFFER_MS = 4_000
private const val PLAYER_BACK_BUFFER_MS = 3_000
private const val PRELOAD_START_MIN_BUFFER_MS = 2_000L
private const val PRELOAD_BUFFER_WAIT_CAP_MS = 1_000L
private const val LOW_MEM_PRELOAD_START_MIN_BUFFER_MS = 4_000L
private const val LOW_MEM_PRELOAD_WAIT_CAP_MS = 2_500L
private const val LOW_MEM_SOURCE_PRELOAD_SETTLE_DELAY_MS = 1_500L
private const val PRELOAD_POLL_INTERVAL_MS = 150L
private const val SOURCE_PRELOAD_WAIT_CAP_MS = 600L
private const val COVER_FADE_OUT_MILLIS = 80

private data class PlaybackAttemptKey(
    val mediaId: String,
    val url: String?,
    val probeAttempt: Int,
    val useSoftwareFallback: Boolean,
    val recoveryGeneration: Int = 0,
)

private suspend fun probePlaybackLooperResponsive(
    looper: Looper,
    timeoutMs: Long,
): Boolean {
    if (timeoutMs <= 0L || looper == Looper.getMainLooper()) return true
    val handler = Handler(looper)
    val ack = CompletableDeferred<Unit>()
    val probe = Runnable { ack.complete(Unit) }
    if (!handler.post(probe)) {
        return false
    }
    return try {
        withTimeoutOrNull(timeoutMs) { ack.await() } != null
    } finally {
        handler.removeCallbacks(probe)
    }
}

private fun computeAudioOnlyReady(player: Player): Boolean {
    if (player.playbackState != Player.STATE_READY) return false
    val groups = player.currentTracks.groups
    return groups.isNotEmpty() && groups.none { it.type == C.TRACK_TYPE_VIDEO }
}

private fun QueuedMediaItem.toMediaItem(): MediaItem = MediaItem.Builder()
    .setUri(url)
    .setMediaId(mediaId)
    .setMimeType(mimeType)
    .build()

private fun snapshotPlayerPlaylist(player: Player): List<Pair<String, String?>> =
    (0 until player.mediaItemCount).map { idx ->
        val item = player.getMediaItemAt(idx)
        item.mediaId to item.localConfiguration?.uri?.toString()
    }

private fun buildDesiredPlaylistWindow(
    activeMediaId: String,
    activeUrl: String,
    activeMimeType: String?,
    adjacentQueue: List<QueuedMediaItem>,
    allowAdjacentQueue: Boolean,
    excludedSpeculativeUrls: Set<String>,
): Pair<Int, List<QueuedMediaItem>> {
    val activeEntry = QueuedMediaItem(activeMediaId, activeUrl, activeMimeType)
    if (!allowAdjacentQueue || adjacentQueue.isEmpty()) {
        return 0 to listOf(activeEntry)
    }
    val filtered = adjacentQueue.mapNotNull { entry ->
        if (entry.mediaId == activeMediaId) {
            activeEntry
        } else if (entry.url in excludedSpeculativeUrls) {
            null
        } else {
            entry
        }
    }
    val activeIdx = filtered.indexOfFirst { it.mediaId == activeMediaId }
    return if (activeIdx >= 0) activeIdx to filtered else 0 to listOf(activeEntry)
}

private fun syncPlaylistAroundCurrent(
    player: Player,
    desiredItems: List<QueuedMediaItem>,
    desiredActiveIndex: Int,
) {
    val activeEntry = desiredItems.getOrNull(desiredActiveIndex) ?: return
    val currentIdx = player.currentMediaItemIndex
    if (currentIdx !in 0 until player.mediaItemCount) return
    val currentItem = player.getMediaItemAt(currentIdx)
    if (currentItem.mediaId != activeEntry.mediaId) return

    if (currentIdx > desiredActiveIndex) {
        player.removeMediaItems(0, currentIdx - desiredActiveIndex)
    }
    val updatedIdx = player.currentMediaItemIndex
    if (updatedIdx !in 0 until player.mediaItemCount) return

    val existingTrailing = ((updatedIdx + 1) until player.mediaItemCount).map { idx ->
        val item = player.getMediaItemAt(idx)
        item.mediaId to item.localConfiguration?.uri?.toString()
    }
    val desiredTrailing = desiredItems.drop(desiredActiveIndex + 1)
    val plan = PlaybackPlaylistPlanner.computeTrailingSyncPlan(existingTrailing, desiredTrailing)
    if (plan.keepTrailingCount < existingTrailing.size) {
        player.removeMediaItems(updatedIdx + 1 + plan.keepTrailingCount, player.mediaItemCount)
    }
    if (plan.itemsToAppend.isNotEmpty()) {
        player.addMediaItems(plan.itemsToAppend.map { it.toMediaItem() })
    }
}

@UnstableApi
@Composable
internal fun MediaPlaybackScreen(
    mediaId: String,
    url: String?,
    title: String,
    cache: MediaCache,
    preloadUrls: List<String> = emptyList(),
    isLive: Boolean = false,
    playbackSpeed: Float = 1f,
    onClose: () -> Unit,
    onAdjacent: (Int) -> Unit = NoOpAdjacent,
    onSettings: (() -> Unit)? = null,
    onDetails: (() -> Unit)? = null,
    danmakuSession: DanmakuPlaybackSession? = null,
    danmakuSettings: DanmakuSettings = DanmakuSettings(),
    resumeCheckpoint: PlaybackCheckpoint? = null,
    onCheckpoint: (PlaybackCheckpoint) -> Unit = {},
    onSaveProgress: (mediaId: String, positionMillis: Long, durationMillis: Long, hasEnded: Boolean) -> Unit = { _, _, _, _ -> },
    fallbackUrls: List<String> = emptyList(),
    onOpenNavigation: (() -> Unit)? = null,
    onRefreshUrl: (suspend () -> String?)? = null,
    preloadQuality: VideoQuality = VideoQuality.AUTO,
    isExternalOverlayOpen: Boolean = false,
    isWaitingForNextVideo: Boolean = false,
    onMenuKeyOverride: (() -> Unit)? = null,
    onDoubleConfirm: (() -> Unit)? = null,
    onLongConfirm: (() -> Unit)? = null,
    showControllerOnConfirm: Boolean = !isLive,
    decoderStrategy: DecoderStrategy = DecoderStrategy.H264_FIRST,
    candidateCodecs: Map<String, StreamCodec> = emptyMap(),
    candidateDimensions: Map<String, Pair<Int, Int>> = emptyMap(),
    hardwareVideoLimits: HardwareVideoLimits? = null,
    deviceSupportsHardwareHevc: Boolean = false,
    emptyUrlMessage: String? = null,
    coverUrls: List<String> = emptyList(),
    coverTargetSizePx: Pair<Int, Int> = PLAYER_COVER_TARGET_SIZE,
    adjacentQueue: List<QueuedMediaItem> = emptyList(),
    allowBackClose: Boolean = true,
    onExitApp: (() -> Unit)? = null,
    externalDanmakuRetryTrigger: Int = 0,
    onDanmakuErrorChanged: (Boolean) -> Unit = {},
    overlayContent: (@Composable BoxScope.(PlaybackOverlayState) -> Unit)? = null,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val memoryTier = remember(context) { DeviceMemoryPolicy.resolveTier(context) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var useSoftwareFallback by remember(mediaId, decoderStrategy) { mutableStateOf(false) }
    var hasAttemptedSoftwareFallback by remember(mediaId, decoderStrategy) { mutableStateOf(false) }
    var pendingFallbackPositionMs by remember(mediaId) { mutableStateOf<Long?>(null) }
    var pendingFallbackShouldPlay by remember(mediaId) { mutableStateOf<Boolean?>(null) }
    val notifiedFallbackToasts = remember(mediaId, decoderStrategy) { mutableSetOf<String>() }
    val triedOversizeIndices = remember(mediaId, decoderStrategy) { mutableSetOf<Int>() }
    val oversizeCallbackRef = remember { AtomicReference<((ExoPlayer, OversizeHardwareEvent) -> Unit)?>(null) }
    val hasAdjacentHandler = onAdjacent !== NoOpAdjacent
    var playerRecoveryGeneration by remember(cache, isLive, hasAdjacentHandler, decoderStrategy) {
        mutableIntStateOf(0)
    }
    var wedgedRecoveryCountForMedia by remember(mediaId, decoderStrategy) { mutableIntStateOf(0) }
    var lastErrorWasWedged by remember(mediaId) { mutableStateOf(false) }
    val wedgedPlayerRef = remember { AtomicReference<ExoPlayer?>(null) }

    val playerSession = remember(
        cache,
        isLive,
        hasAdjacentHandler,
        decoderStrategy,
        useSoftwareFallback,
        playerRecoveryGeneration,
    ) {
        val dataSource = if (isLive) cache.createStreamingDataSourceFactory() else cache.createDataSourceFactory()
        val (minBufferMs, maxBufferMs) = DeviceMemoryPolicy.resolveBufferDurationsMs(memoryTier)
        val targetBufferBytes = DeviceMemoryPolicy.resolveTargetBufferBytes(context)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                minBufferMs,
                maxBufferMs,
                resolveBufferForPlaybackMs(isLive),
                PLAYER_BUFFER_AFTER_REBUFFER_MS,
            )
            // Keep one short rewind step buffered while capping total heap allocation
            // so high-bitrate long streams cannot balloon memory on low-RAM projectors.
            .setBackBuffer(PLAYER_BACK_BUFFER_MS, /* retainBackBufferFromKeyframe = */ true)
            .setTargetBufferBytes(targetBufferBytes)
            .build()
        val codecSelector = DecoderCapabilityChecker.buildMediaCodecSelector(
            strategy = decoderStrategy,
            useSoftwareFallback = useSoftwareFallback,
        )
        val sessionPlayerRef = AtomicReference<ExoPlayer?>(null)
        val renderersFactory = SafeVideoRenderersFactory(
            context = context,
            strategy = decoderStrategy,
            useSoftwareFallback = useSoftwareFallback,
            onOversizeHardwareRejected = { event ->
                mainHandler.post {
                    val sourcePlayer = sessionPlayerRef.get() ?: return@post
                    oversizeCallbackRef.get()?.invoke(sourcePlayer, event)
                }
            },
        )
            .setMediaCodecSelector(codecSelector)
            .setEnableDecoderFallback(true)
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSource)
        if (!isLive && !useSoftwareFallback && hasAdjacentHandler) {
            MediaPreloadCoordinator.createSession(
                context = context,
                memoryTier = memoryTier,
                mediaSourceFactory = mediaSourceFactory,
                renderersFactory = renderersFactory,
                loadControl = loadControl,
            ).also { sessionPlayerRef.set(it.player) }
        } else {
            PlayerPreloadSession(
                player = ExoPlayer.Builder(context, renderersFactory)
                    .setLoadControl(loadControl)
                    .setMediaSourceFactory(mediaSourceFactory)
                    .setDetachSurfaceTimeoutMs(PLAYER_DETACH_SURFACE_TIMEOUT_MS)
                    .setReleaseTimeoutMs(PLAYER_RELEASE_TIMEOUT_MS)
                    .build(),
                coordinator = null,
            ).also { sessionPlayerRef.set(it.player) }
        }
    }
    val player = playerSession.player
    val latestPlayer by rememberUpdatedState(player)
    val preloadCoordinator = playerSession.coordinator
    // ON_STOP temporarily pauses the player; retain the user's intent separately.
    var resumeOnStart by remember(player) { mutableStateOf(false) }
    var isPlayerPlayWhenReady by remember(player) { mutableStateOf(true) }
    var playerPlaybackState by remember(player) { mutableIntStateOf(Player.STATE_IDLE) }
    var sourcePreloadSyncAttemptKey by remember(player) { mutableStateOf<PlaybackAttemptKey?>(null) }
    var renderedAttemptKey by remember(player) { mutableStateOf<PlaybackAttemptKey?>(null) }
    var preparedAttemptKey by remember(player) { mutableStateOf<PlaybackAttemptKey?>(null) }
    var audioOnlyAttemptKey by remember(player) { mutableStateOf<PlaybackAttemptKey?>(null) }
    var recoveredLiveWindowUrl by remember(player) { mutableStateOf<String?>(null) }
    var interactionTick by remember { mutableIntStateOf(0) }

    val captureCheckpoint = {
        player.currentMediaItem?.let { media ->
            val positionMillis = if (isLive || player.playbackState == Player.STATE_ENDED) {
                0L
            } else {
                player.currentPosition.coerceAtLeast(0L)
            }
            val shouldPlay = when {
                player.playbackState == Player.STATE_ENDED -> true
                lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) -> player.playWhenReady
                else -> resumeOnStart
            }
            PlaybackCheckpoint(media.mediaId, positionMillis, shouldPlay)
        }
    }
    // Android saves instance state before composition disposal. Read the current
    // player here, rather than relying on the later navigation checkpoint callback.
    val savedCheckpoint = rememberSaveable(
        mediaId,
        isLive,
        saver = listSaver<PlaybackCheckpoint, Any>(
            save = { fallback ->
                val checkpoint = captureCheckpoint() ?: fallback
                listOf(checkpoint.mediaId, checkpoint.positionMillis, checkpoint.shouldPlay)
            },
            restore = { PlaybackCheckpoint(it[0] as String, it[1] as Long, it[2] as Boolean) },
        ),
    ) { resumeCheckpoint?.takeIf { it.mediaId == mediaId } ?: PlaybackCheckpoint(mediaId, 0L, true) }

    val applicationPreloader = (context.applicationContext as? MyDvApplication)?.videoPreloader
    val preloader = remember(cache, context) {
        applicationPreloader ?: VideoPreloader(context, cache)
    }
    val initialCandidates = remember(url, fallbackUrls) {
        buildList {
            if (url != null) add(url)
            for (fallback in fallbackUrls) {
                if (fallback.isNotBlank() && fallback !in this) {
                    add(fallback)
                }
            }
        }
    }
    var candidateUrls by remember(mediaId, url, fallbackUrls) { mutableStateOf(initialCandidates) }
    var candidateIndex by remember(mediaId, url, fallbackUrls) { mutableIntStateOf(0) }
    var hasAutoRefreshed by remember(mediaId) { mutableStateOf(false) }
    var refreshAttempt by remember(mediaId) { mutableIntStateOf(0) }
    var isManualRefresh by remember(mediaId) { mutableStateOf(false) }
    var pendingFailureError by remember(mediaId) { mutableStateOf<String?>(null) }

    val activeUrl = candidateUrls.getOrNull(candidateIndex)

    var error by remember(mediaId) { mutableStateOf<String?>(null) }
    var typeProbeAttempt by remember(activeUrl, mediaId) { mutableIntStateOf(0) }
    var hasTypeProbeFailed by remember(activeUrl, mediaId) { mutableStateOf(false) }
    val currentAttemptKey = PlaybackAttemptKey(
        mediaId = mediaId,
        url = activeUrl,
        probeAttempt = typeProbeAttempt,
        useSoftwareFallback = useSoftwareFallback,
        recoveryGeneration = playerRecoveryGeneration,
    )
    val hasRenderedFirstFrame = renderedAttemptKey == currentAttemptKey
    val isAudioOnlyReady = audioOnlyAttemptKey == currentAttemptKey
    val isReadyForPreload = hasRenderedFirstFrame || isAudioOnlyReady
    val isAttemptPrepared = preparedAttemptKey == currentAttemptKey
    val latestAttemptKey by rememberUpdatedState(currentAttemptKey)
    LaunchedEffect(isReadyForPreload, error, preloadCoordinator) {
        if (isReadyForPreload || error != null) {
            preloadCoordinator?.markActiveHandOffConsumed()
        }
    }
    var isMenuVisible by remember { mutableStateOf(false) }
    var playerView by remember { mutableStateOf<RemotePlayerView?>(null) }
    var seekPreview by remember(mediaId) { mutableStateOf(SeekPreviewState()) }
    val isSeekPreviewVisible by remember(mediaId) { derivedStateOf { seekPreview.isVisible } }
    var hasDanmakuError by remember(mediaId) { mutableStateOf(false) }
    var danmakuRetryTrigger by remember(mediaId) { mutableIntStateOf(0) }
    val latestOnDanmakuErrorChanged by rememberUpdatedState(onDanmakuErrorChanged)

    LaunchedEffect(isLive) {
        if (isLive) {
            seekPreview = SeekPreviewState()
        }
    }
    LaunchedEffect(mediaId, hasDanmakuError) {
        latestOnDanmakuErrorChanged(hasDanmakuError)
    }
    DisposableEffect(mediaId) {
        onDispose {
            latestOnDanmakuErrorChanged(false)
        }
    }

    LaunchedEffect(isExternalOverlayOpen) {
        if (isExternalOverlayOpen) {
            playerView?.cancelPendingSeek()
        }
    }

    var isExplicitlyClosing by remember { mutableStateOf(false) }
    var isLifecycleStarted by remember(lifecycle) {
        mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    var lifecycleResumeTick by remember(player) { mutableIntStateOf(0) }
    val latestHasRenderedFirstFrame by rememberUpdatedState(hasRenderedFirstFrame)
    val latestIsAudioOnlyReady by rememberUpdatedState(isAudioOnlyReady)
    val latestIsAttemptPrepared by rememberUpdatedState(isAttemptPrepared)
    val latestIsPlayerPlayWhenReady by rememberUpdatedState(isPlayerPlayWhenReady)
    val latestError by rememberUpdatedState(error)
    var coverFailed by remember(mediaId, coverUrls) { mutableStateOf(false) }
    val autoAdvancedRenderedMediaId = remember(player) { AtomicReference<String?>(null) }
    val failedSpeculativeQueueUrls = remember(player) { mutableSetOf<String>() }
    val switchStartedAtMs = remember(player) { AtomicReference<Pair<PlaybackAttemptKey, Long>?>(null) }
    val switchUsedPreload = remember(player) { AtomicReference<Pair<PlaybackAttemptKey, Boolean>?>(null) }
    val advance by rememberUpdatedState(onAdjacent)
    val currentMediaId by rememberUpdatedState(mediaId)
    val currentActiveUrl by rememberUpdatedState(activeUrl)
    val currentAdjacentQueue by rememberUpdatedState(adjacentQueue)
    val currentPreloads by rememberUpdatedState(preloadUrls)
    val currentPreloadQuality by rememberUpdatedState(preloadQuality)
    val currentFallbackUrls by rememberUpdatedState(fallbackUrls)
    val saveCheckpoint by rememberUpdatedState(onCheckpoint)
    val latestOnSaveProgress by rememberUpdatedState(onSaveProgress)
    val refreshUrlCallback by rememberUpdatedState(onRefreshUrl)

    fun flushActiveMediaProgress(forceEndedMediaId: String? = null) {
        if (isLive) return
        if (forceEndedMediaId != null) {
            latestOnSaveProgress(forceEndedMediaId, 0L, 0L, true)
            return
        }
        if (player.isReleased) return
        val item = player.currentMediaItem ?: return
        if (player.playbackState == Player.STATE_IDLE) return
        val ended = player.playbackState == Player.STATE_ENDED
        val positionMillis = if (ended) 0L else player.currentPosition.coerceAtLeast(0L)
        val durationMillis = player.duration.coerceAtLeast(0L)
        latestOnSaveProgress(item.mediaId, positionMillis, durationMillis, ended)
    }
    val currentFlushActiveMediaProgress by rememberUpdatedState(::flushActiveMediaProgress)
    val currentMenuKeyOverride by rememberUpdatedState(onMenuKeyOverride)
    val currentDoubleConfirm by rememberUpdatedState(onDoubleConfirm)
    val currentLongConfirm by rememberUpdatedState(onLongConfirm)

    fun playbackFailureMessage(): String = when {
        isLive && onSettings != null -> "直播连接中断或已停播，请重试或切换清晰度"
        isLive -> "直播连接中断或已停播，请重试或返回列表"
        onSettings != null -> "播放失败，请重试或切换清晰度"
        else -> "播放失败，请重试或返回列表"
    }

    fun handleFallbackFailure(
        reason: FallbackFailureReason,
        failureMessage: String,
        fromTypeProbe: Boolean,
    ) {
        val decision = FirstFrameFallbackController.decideFallback(
            candidateUrls = candidateUrls,
            candidateIndex = candidateIndex,
            candidateCodecs = candidateCodecs,
            strategy = decoderStrategy,
            useSoftwareFallback = useSoftwareFallback,
            hasAttemptedSoftwareFallback = hasAttemptedSoftwareFallback,
            reason = reason,
        )
        decision.toastMessage?.let { toastText ->
            if (notifiedFallbackToasts.add(toastText)) {
                Toast.makeText(context, toastText, Toast.LENGTH_LONG).show()
            }
        }
        when {
            decision.activateSoftwareFallback -> {
                error = null
                hasTypeProbeFailed = false
                pendingFallbackPositionMs = if (isLive) 0L else player.currentPosition.coerceAtLeast(0L)
                pendingFallbackShouldPlay = if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    player.playWhenReady
                } else {
                    resumeOnStart
                }
                hasAttemptedSoftwareFallback = true
                useSoftwareFallback = true
                val targetIndex = decision.nextCandidateIndex ?: 0
                if (targetIndex == candidateIndex) {
                    typeProbeAttempt++
                } else {
                    candidateIndex = targetIndex
                }
            }
            decision.nextCandidateIndex != null -> {
                error = null
                hasTypeProbeFailed = false
                candidateIndex = decision.nextCandidateIndex
            }
            refreshUrlCallback != null && !hasAutoRefreshed -> {
                hasAutoRefreshed = true
                isManualRefresh = false
                hasTypeProbeFailed = fromTypeProbe
                pendingFailureError = decision.terminalHint ?: failureMessage
                refreshAttempt++
            }
            else -> {
                hasTypeProbeFailed = fromTypeProbe
                preloadCoordinator?.markActiveHandOffConsumed()
                error = decision.terminalHint ?: failureMessage
            }
        }
    }

    fun triggerWedgedPlayerRecovery(triggerTag: String) {
        if (
            player !== latestPlayer ||
            player === wedgedPlayerRef.get() ||
            (lastErrorWasWedged && error != null) ||
            isExplicitlyClosing ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) {
            return
        }
        val decision = FirstFrameFallbackController.decideWedgedPlayerRecovery(
            priorRecoveriesForMedia = wedgedRecoveryCountForMedia,
            useSoftwareFallback = useSoftwareFallback,
            strategy = decoderStrategy,
        )
        runCatching {
            Log.w(
                "MyDvPlayback",
                "wedgedRecovery trigger=$triggerTag mediaId=$mediaId prior=$wedgedRecoveryCountForMedia " +
                    "recreate=${decision.recreatePlayer} sw=${decision.activateSoftwareFallback}",
            )
        }
        decision.toastMessage?.let { toastText ->
            if (notifiedFallbackToasts.add(toastText)) {
                Toast.makeText(context, toastText, Toast.LENGTH_LONG).show()
            }
        }
        if (decision.recreatePlayer) {
            wedgedPlayerRef.set(player)
            wedgedRecoveryCountForMedia++
            error = null
            lastErrorWasWedged = false
            hasTypeProbeFailed = false
            pendingFallbackPositionMs = if (isLive || !hasRenderedFirstFrame) {
                0L
            } else {
                player.currentPosition.coerceAtLeast(0L)
            }
            pendingFallbackShouldPlay = if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                isPlayerPlayWhenReady
            } else {
                resumeOnStart
            }
            if (decision.activateSoftwareFallback) {
                hasAttemptedSoftwareFallback = true
                useSoftwareFallback = true
            }
            playerRecoveryGeneration++
        } else {
            preloadCoordinator?.markActiveHandOffConsumed()
            lastErrorWasWedged = true
            error = decision.terminalError ?: playbackFailureMessage()
        }
    }

    fun handleClose() {
        flushActiveMediaProgress(null)
        isExplicitlyClosing = true
        onClose()
    }

    val currentHandleFallbackFailure by rememberUpdatedState(::handleFallbackFailure)
    val currentTriggerWedgedPlayerRecovery by rememberUpdatedState(::triggerWedgedPlayerRecovery)
    val currentPlaybackFailureMessage by rememberUpdatedState(::playbackFailureMessage)
    val latestCandidateUrls by rememberUpdatedState(candidateUrls)
    val latestCandidateIndex by rememberUpdatedState(candidateIndex)
    val latestCandidateCodecs by rememberUpdatedState(candidateCodecs)
    val latestCandidateDimensions by rememberUpdatedState(candidateDimensions)
    val latestHardwareVideoLimits by rememberUpdatedState(hardwareVideoLimits)
    val latestSupportsHardwareHevc by rememberUpdatedState(deviceSupportsHardwareHevc)
    val latestDecoderStrategy by rememberUpdatedState(decoderStrategy)
    val latestUseSoftwareFallback by rememberUpdatedState(useSoftwareFallback)
    val latestIsLive by rememberUpdatedState(isLive)
    val latestTriedOversizeIndices by rememberUpdatedState(triedOversizeIndices)
    val latestNotifiedToasts by rememberUpdatedState(notifiedFallbackToasts)
    DisposableEffect(Unit) {
        oversizeCallbackRef.set { sourcePlayer, event ->
            val activeMediaId = currentMediaId
            val activeTargetUrl = currentActiveUrl
            val playerCurrentItem = sourcePlayer.currentMediaItem
            if (
                sourcePlayer !== latestPlayer ||
                sourcePlayer === wedgedPlayerRef.get() ||
                isExplicitlyClosing ||
                latestIsLive ||
                latestUseSoftwareFallback ||
                latestError != null ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
                activeTargetUrl == null ||
                event.sourceMediaId != activeMediaId ||
                event.sourceUrl != activeTargetUrl ||
                playerCurrentItem?.mediaId != activeMediaId ||
                playerCurrentItem.localConfiguration?.uri?.toString() != activeTargetUrl
            ) {
                return@set
            }
            val currentIdx = latestCandidateIndex
            val decision = FirstFrameFallbackController.decideOversizeHardwareFallback(
                candidateUrls = latestCandidateUrls,
                candidateIndex = currentIdx,
                candidateCodecs = latestCandidateCodecs,
                candidateDimensions = latestCandidateDimensions,
                strategy = latestDecoderStrategy,
                hardwareVideoLimits = latestHardwareVideoLimits,
                deviceSupportsHardwareHevc = latestSupportsHardwareHevc,
                actualWidth = event.width,
                actualHeight = event.height,
                actualMimeType = event.mimeType,
                triedOversizeIndices = latestTriedOversizeIndices,
            ) ?: return@set
            val nextIdx = decision.nextCandidateIndex ?: return@set
            latestTriedOversizeIndices.add(currentIdx)
            runCatching {
                Log.i(
                    "MyDvPlayback",
                    "oversizeFallback mediaId=$activeMediaId actual=${event.width}x${event.height} " +
                        "mime=${event.mimeType} from=$currentIdx to=$nextIdx",
                )
            }
            decision.toastMessage?.let { toastText ->
                if (latestNotifiedToasts.add(toastText)) {
                    Toast.makeText(context, toastText, Toast.LENGTH_LONG).show()
                }
            }
            error = null
            hasTypeProbeFailed = false
            candidateIndex = nextIdx
        }
        onDispose {
            oversizeCallbackRef.set(null)
        }
    }

    BackHandler(enabled = isMenuVisible || allowBackClose) {
        if (isMenuVisible) isMenuVisible = false else handleClose()
    }

    LaunchedEffect(refreshAttempt, mediaId) {
        if (refreshAttempt == 0) return@LaunchedEffect
        val callback = refreshUrlCallback
        val manual = isManualRefresh
        val failedUrl = activeUrl
        if (callback == null) {
            error = pendingFailureError ?: currentPlaybackFailureMessage()
            return@LaunchedEffect
        }
        val freshUrl = try {
            callback()
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Throwable) {
            null
        }
        withContext(Dispatchers.Main.immediate) {
            if (!freshUrl.isNullOrBlank() && (freshUrl.startsWith("https://") || freshUrl.startsWith("http://"))) {
                error = null
                pendingFailureError = null
                hasTypeProbeFailed = false
                triedOversizeIndices.clear()
                candidateUrls = buildList {
                    add(freshUrl)
                    for (fallback in currentFallbackUrls) {
                        if (fallback.isNotBlank() && fallback !in this) {
                            add(fallback)
                        }
                    }
                }
                candidateIndex = 0
                if (freshUrl == failedUrl) {
                    typeProbeAttempt++
                }
            } else if (manual && activeUrl != null) {
                error = null
                pendingFailureError = null
                if (hasTypeProbeFailed || !isLive) {
                    typeProbeAttempt++
                } else {
                    if (player.isCommandAvailable(Player.COMMAND_SEEK_TO_DEFAULT_POSITION)) {
                        player.seekToDefaultPosition()
                    }
                    player.prepare()
                    player.play()
                }
            } else {
                error = pendingFailureError ?: currentPlaybackFailureMessage()
            }
        }
    }

    LaunchedEffect(activeUrl, mediaId, player, typeProbeAttempt) {
        // Keep player access on its application looper even when the composition
        // coroutine uses a test/frame continuation interceptor rather than Main.
        withContext(Dispatchers.Main.immediate) {
            val attemptStartElapsedMs = SystemClock.elapsedRealtime()
            val attemptKey = PlaybackAttemptKey(
                mediaId = mediaId,
                url = activeUrl,
                probeAttempt = typeProbeAttempt,
                useSoftwareFallback = useSoftwareFallback,
                recoveryGeneration = playerRecoveryGeneration,
            )
            error = null
            lastErrorWasWedged = false
            hasTypeProbeFailed = false
            if (audioOnlyAttemptKey == attemptKey) {
                audioOnlyAttemptKey = null
            }
            val currentItem = player.currentMediaItem
            val isAlreadyAutoActive = !isLive &&
                preloadCoordinator == null &&
                currentItem?.mediaId == mediaId &&
                currentItem.localConfiguration?.uri?.toString() == activeUrl &&
                typeProbeAttempt == 0 &&
                candidateIndex == 0 &&
                !useSoftwareFallback
            if (isAlreadyAutoActive) {
                val shouldPlay = if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    player.playWhenReady
                } else {
                    resumeOnStart
                }
                resumeOnStart = shouldPlay
                val effectivePlayWhenReady = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && shouldPlay
                isPlayerPlayWhenReady = effectivePlayWhenReady
                if (player.playWhenReady != effectivePlayWhenReady) {
                    player.playWhenReady = effectivePlayWhenReady
                }
                if (autoAdvancedRenderedMediaId.get() == mediaId) {
                    renderedAttemptKey = attemptKey
                }
                preparedAttemptKey = attemptKey
                val allowQueue = hasAdjacentHandler && !hasAutoRefreshed
                val (desiredIdx, desiredItems) = buildDesiredPlaylistWindow(
                    activeMediaId = mediaId,
                    activeUrl = activeUrl.orEmpty(),
                    activeMimeType = currentItem.localConfiguration?.mimeType,
                    adjacentQueue = currentAdjacentQueue,
                    allowAdjacentQueue = allowQueue,
                    excludedSpeculativeUrls = failedSpeculativeQueueUrls,
                )
                syncPlaylistAroundCurrent(player, desiredItems, desiredIdx)
                playerPlaybackState = player.playbackState
                if (computeAudioOnlyReady(player)) {
                    audioOnlyAttemptKey = attemptKey
                } else if (audioOnlyAttemptKey == attemptKey) {
                    audioOnlyAttemptKey = null
                }
                return@withContext
            }

            if (renderedAttemptKey == attemptKey) {
                renderedAttemptKey = null
            }
            if (preparedAttemptKey == attemptKey) {
                preparedAttemptKey = null
            }
            if (activeUrl == null || (!activeUrl.startsWith("https://") && !activeUrl.startsWith("http://"))) {
                if (activeUrl != null && candidateIndex + 1 < candidateUrls.size) {
                    candidateIndex++
                    return@withContext
                }
                player.stop()
                switchStartedAtMs.set(null)
                switchUsedPreload.set(null)
                preloadCoordinator?.releaseSupersededHandOff(null)
                preloadCoordinator?.clearPending()
                error = emptyUrlMessage ?: if (isLive) "直播已结束或暂无可用直播流" else "此内容暂无可播放地址"
            } else {
                if (!isLive && currentItem != null && currentItem.mediaId != mediaId) {
                    flushActiveMediaProgress(null)
                }
                val fallbackPosition = pendingFallbackPositionMs
                val fallbackPlay = pendingFallbackShouldPlay
                val isSameMedia = player.currentMediaItem?.mediaId == mediaId
                val resume = savedCheckpoint.takeIf { !isSameMedia && it.mediaId == mediaId }
                val position = when {
                    isLive -> 0L
                    fallbackPosition != null -> fallbackPosition
                    isSameMedia -> player.currentPosition.coerceAtLeast(0L)
                    else -> resume?.positionMillis ?: 0L
                }
                val shouldPlay = when {
                    fallbackPlay != null -> fallbackPlay
                    isSameMedia -> if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) player.playWhenReady else resumeOnStart
                    else -> resume?.shouldPlay ?: true
                }
                pendingFallbackPositionMs = null
                pendingFallbackShouldPlay = null
                val uri = activeUrl.toUri()
                val allowStaticTypeInference = typeProbeAttempt == 0
                val resolution = try {
                    (if (allowStaticTypeInference) MediaTypeResolver.inferFromUri(uri) else null)
                        ?: runInterruptible(Dispatchers.IO) {
                            MediaTypeResolver(cache).resolve(
                                uri,
                                allowCached = !isLive,
                                allowStaticInference = allowStaticTypeInference,
                            )
                        }
                } catch (probeError: IOException) {
                    // HTTP reads may report interruption as IOException. A superseded
                    // request must not stop the player already prepared by the new effect.
                    currentCoroutineContext().ensureActive()
                    val statusCode = (probeError as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                    if (statusCode in RANGE_REJECTED_HTTP_CODES) {
                        MediaTypeResolver.Resolution(isHls = false)
                    } else {
                        player.stop()
                        switchStartedAtMs.set(null)
                        switchUsedPreload.set(null)
                        preloadCoordinator?.releaseSupersededHandOff(null)
                        preloadCoordinator?.clearPending()
                        currentHandleFallbackFailure(FallbackFailureReason.OTHER, "无法读取播放地址，请重试", true)
                        return@withContext
                    }
                }
                currentCoroutineContext().ensureActive()
                resumeOnStart = shouldPlay
                val effectivePlayWhenReady = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && shouldPlay
                isPlayerPlayWhenReady = effectivePlayWhenReady
                val allowQueue = !isLive &&
                    hasAdjacentHandler &&
                    !useSoftwareFallback &&
                    candidateIndex == 0 &&
                    !hasAutoRefreshed &&
                    typeProbeAttempt == 0
                autoAdvancedRenderedMediaId.compareAndSet(mediaId, null)
                val usedPreloadedSource: Boolean
                if (preloadCoordinator != null) {
                    val preloadedSource = if (allowQueue && position == 0L && !isSameMedia) {
                        preloadCoordinator.consumePreloadedSource(mediaId = mediaId, url = activeUrl)
                    } else {
                        null
                    }
                    if (preloadedSource != null) {
                        usedPreloadedSource = true
                        // Pause secondary (+2) preloading until the new video renders its first frame,
                        // without calling invalidate() before ExoPlayer consumes preloadingMediaPeriodAndKey.
                        preloadCoordinator.suspendPendingForSwitch()
                        player.setMediaSource(preloadedSource, 0L)
                        preloadCoordinator.releaseSupersededHandOff(preloadedSource.mediaItem)
                    } else {
                        usedPreloadedSource = false
                        val activeItem = QueuedMediaItem(mediaId, activeUrl, resolution.mimeType).toMediaItem()
                        player.setMediaItem(activeItem, position)
                        preloadCoordinator.releaseSupersededHandOff(null)
                        // Release stale preloads immediately so cold/backward/resume switches keep the
                        // full playback looper and shared Allocator budget dedicated to first-frame startup.
                        preloadCoordinator.clearPending()
                    }
                } else {
                    usedPreloadedSource = false
                    val (desiredIdx, desiredItems) = buildDesiredPlaylistWindow(
                        activeMediaId = mediaId,
                        activeUrl = activeUrl,
                        activeMimeType = resolution.mimeType,
                        adjacentQueue = currentAdjacentQueue,
                        allowAdjacentQueue = allowQueue,
                        excludedSpeculativeUrls = failedSpeculativeQueueUrls,
                    )
                    val existingTimelineIndex = if (allowQueue && position == 0L && !isSameMedia) {
                        PlaybackPlaylistPlanner.findMatchingIndex(
                            existing = snapshotPlayerPlaylist(player),
                            targetMediaId = mediaId,
                            targetUrl = activeUrl,
                        )
                    } else {
                        -1
                    }
                    if (existingTimelineIndex >= 0) {
                        if (existingTimelineIndex != player.currentMediaItemIndex) {
                            player.seekTo(existingTimelineIndex, position)
                        } else if (position > 0L) {
                            player.seekTo(position)
                        }
                        syncPlaylistAroundCurrent(player, desiredItems, desiredIdx)
                    } else {
                        player.setMediaItems(
                            desiredItems.map { it.toMediaItem() },
                            desiredIdx,
                            position,
                        )
                    }
                }
                switchStartedAtMs.set(attemptKey to attemptStartElapsedMs)
                switchUsedPreload.set(attemptKey to usedPreloadedSource)
                player.prepare()
                preparedAttemptKey = attemptKey
                player.playWhenReady = effectivePlayWhenReady
                playerPlaybackState = player.playbackState
                if (computeAudioOnlyReady(player)) {
                    audioOnlyAttemptKey = attemptKey
                    preloadCoordinator?.markActiveHandOffConsumed()
                } else if (audioOnlyAttemptKey == attemptKey) {
                    audioOnlyAttemptKey = null
                }
            }
        }
    }

    LaunchedEffect(
        adjacentQueue,
        mediaId,
        activeUrl,
        player,
        preloadCoordinator,
        isLive,
        useSoftwareFallback,
        candidateIndex,
        typeProbeAttempt,
        hasAutoRefreshed,
        hasAdjacentHandler,
        isAttemptPrepared,
        isReadyForPreload,
        error,
        lifecycleResumeTick,
    ) {
        val coordinator = preloadCoordinator
        if (
            isLive ||
            !hasAdjacentHandler ||
            useSoftwareFallback ||
            candidateIndex != 0 ||
            hasAutoRefreshed ||
            typeProbeAttempt != 0 ||
            error != null
        ) {
            if (coordinator != null) {
                withContext(Dispatchers.Main.immediate) {
                    coordinator.clearPending()
                }
            }
            return@LaunchedEffect
        }
        if (!isAttemptPrepared || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            return@LaunchedEffect
        }
        val activeTargetUrl = activeUrl ?: return@LaunchedEffect
        if (coordinator != null) {
            if (!isReadyForPreload) return@LaunchedEffect
            if (memoryTier == DeviceMemoryPolicy.MemoryTier.LOW) {
                delay(LOW_MEM_SOURCE_PRELOAD_SETTLE_DELAY_MS)
                withContext(Dispatchers.Main.immediate) {
                    var waitedMs = 0L
                    while (waitedMs < LOW_MEM_PRELOAD_WAIT_CAP_MS) {
                        val bufferedAheadMs = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0L)
                        if (bufferedAheadMs >= LOW_MEM_PRELOAD_START_MIN_BUFFER_MS || !player.playWhenReady) break
                        delay(PRELOAD_POLL_INTERVAL_MS)
                        waitedMs += PRELOAD_POLL_INTERVAL_MS
                    }
                }
            }
            withContext(Dispatchers.Main.immediate) {
                val upcoming = MediaPreloadPlanner.extractUpcomingItems(
                    adjacentQueue = adjacentQueue,
                    activeMediaId = mediaId,
                    excludedUrls = failedSpeculativeQueueUrls,
                    maxAheadItems = coordinator.maxAheadItems,
                )
                coordinator.syncUpcoming(upcoming)
                sourcePreloadSyncAttemptKey = currentAttemptKey
            }
            return@LaunchedEffect
        }
        withContext(Dispatchers.Main.immediate) {
            val currentItem = player.currentMediaItem ?: return@withContext
            if (currentItem.mediaId != mediaId || currentItem.localConfiguration?.uri?.toString() != activeTargetUrl) {
                return@withContext
            }
            val (desiredIdx, desiredItems) = buildDesiredPlaylistWindow(
                activeMediaId = mediaId,
                activeUrl = activeTargetUrl,
                activeMimeType = currentItem.localConfiguration?.mimeType,
                adjacentQueue = adjacentQueue,
                allowAdjacentQueue = true,
                excludedSpeculativeUrls = failedSpeculativeQueueUrls,
            )
            syncPlaylistAroundCurrent(player, desiredItems, desiredIdx)
        }
    }

    // Scoped to the ExoPlayer instance (NOT mediaId/activeUrl) so frantic remote key presses
    // while ExoPlayer:Playback is wedged in OMX flush() cannot keep resetting the watchdog timer.
    LaunchedEffect(player, lifecycleResumeTick) {
        val playbackLooper = player.playbackLooper
        if (playbackLooper == Looper.getMainLooper()) return@LaunchedEffect
        while (true) {
            snapshotFlow {
                currentActiveUrl != null &&
                    latestIsAttemptPrepared &&
                    !latestHasRenderedFirstFrame &&
                    !latestIsAudioOnlyReady &&
                    latestIsPlayerPlayWhenReady &&
                    latestError == null &&
                    isLifecycleStarted &&
                    !isExplicitlyClosing &&
                    player === latestPlayer &&
                    player !== wedgedPlayerRef.get()
            }.first { it }
            // Grace window so normal ~242ms transitions render before any Handler probe is posted.
            // Do not cancel this grace window on mediaId/activeUrl switches when no frame rendered.
            val resolvedBeforeProbe = withTimeoutOrNull(PLAYBACK_WATCHDOG_INITIAL_DELAY_MS) {
                snapshotFlow {
                    latestHasRenderedFirstFrame ||
                        latestIsAudioOnlyReady ||
                        latestError != null ||
                        !isLifecycleStarted ||
                        isExplicitlyClosing ||
                        player !== latestPlayer ||
                        player === wedgedPlayerRef.get()
                }.first { it }
            } != null
            if (resolvedBeforeProbe) {
                if (!isLifecycleStarted || isExplicitlyClosing || player !== latestPlayer || player === wedgedPlayerRef.get()) {
                    break
                }
                continue
            }
            val responsive = probePlaybackLooperResponsive(
                looper = playbackLooper,
                timeoutMs = PLAYBACK_LOOPER_STALL_TIMEOUT_MS,
            )
            if (!responsive) {
                withContext(Dispatchers.Main.immediate) {
                    if (
                        player === latestPlayer &&
                        player !== wedgedPlayerRef.get() &&
                        !isExplicitlyClosing &&
                        lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                        !latestHasRenderedFirstFrame &&
                        !latestIsAudioOnlyReady &&
                        latestError == null
                    ) {
                        currentTriggerWedgedPlayerRecovery("looper_watchdog")
                    }
                }
                if (
                    player !== latestPlayer ||
                    player === wedgedPlayerRef.get() ||
                    isExplicitlyClosing ||
                    !isLifecycleStarted
                ) {
                    break
                }
            }
            // Playback looper is responsive (slow network/buffering); wait until the attempt
            // changes or resolves instead of polling continuously.
            val observedAttempt = latestAttemptKey
            snapshotFlow {
                latestAttemptKey != observedAttempt ||
                    latestHasRenderedFirstFrame ||
                    latestIsAudioOnlyReady ||
                    latestError != null ||
                    !isLifecycleStarted ||
                    isExplicitlyClosing ||
                    player !== latestPlayer ||
                    player === wedgedPlayerRef.get()
            }.first { it }
        }
    }

    LaunchedEffect(
        activeUrl,
        mediaId,
        player,
        typeProbeAttempt,
        isAttemptPrepared,
        hasRenderedFirstFrame,
        isPlayerPlayWhenReady,
        error,
        decoderStrategy,
        useSoftwareFallback,
        playerRecoveryGeneration,
        lifecycleResumeTick,
    ) {
        if (
            activeUrl == null ||
            !isAttemptPrepared ||
            hasRenderedFirstFrame ||
            !isPlayerPlayWhenReady ||
            error != null ||
            isExplicitlyClosing ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) {
            return@LaunchedEffect
        }
        delay(FIRST_FRAME_TIMEOUT_MS)
        val looperResponsive = probePlaybackLooperResponsive(
            looper = player.playbackLooper,
            timeoutMs = 1_500L,
        )
        withContext(Dispatchers.Main.immediate) {
            if (
                player !== latestPlayer ||
                player === wedgedPlayerRef.get() ||
                isExplicitlyClosing ||
                hasRenderedFirstFrame ||
                error != null ||
                !isPlayerPlayWhenReady ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            ) {
                return@withContext
            }
            if (!looperResponsive) {
                currentTriggerWedgedPlayerRecovery("first_frame_timeout_wedged")
                return@withContext
            }
            val isAudioOnlyReady = player.playbackState == Player.STATE_READY &&
                player.currentTracks.groups.isNotEmpty() &&
                player.currentTracks.groups.none { it.type == C.TRACK_TYPE_VIDEO }
            if (!isAudioOnlyReady) {
                val isPureNetworkBufferingStall = player.playbackState == Player.STATE_BUFFERING &&
                    player.bufferedPosition <= player.currentPosition &&
                    player.currentTracks.groups.none { it.type == C.TRACK_TYPE_VIDEO }
                val timeoutReason = if (isPureNetworkBufferingStall) {
                    FallbackFailureReason.OTHER
                } else {
                    FallbackFailureReason.FIRST_FRAME_TIMEOUT
                }
                currentHandleFallbackFailure(
                    timeoutReason,
                    currentPlaybackFailureMessage(),
                    false,
                )
            }
        }
    }

    val shouldOwnFocus = !isMenuVisible && error == null && !isExternalOverlayOpen

    LaunchedEffect(playbackSpeed, player) { player.setPlaybackSpeed(playbackSpeed) }
    LaunchedEffect(shouldOwnFocus, playerView) {
        if (shouldOwnFocus) {
            // Wait for any dialog window to detach before returning native key focus.
            withFrameNanos { playerView?.ensurePlayerFocus() }
        }
    }
    LaunchedEffect(
        preloadUrls,
        preloadQuality,
        preloader,
        preloadCoordinator,
        isLive,
        isReadyForPreload,
        error,
        candidateIndex,
        hasAutoRefreshed,
        typeProbeAttempt,
        useSoftwareFallback,
        lifecycleResumeTick,
    ) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@LaunchedEffect
        if (preloadUrls.isEmpty() || preloadUrls.all { it.isBlank() } || error != null) return@LaunchedEffect
        var orderedUrls = preloadUrls
        if (!isLive) {
            if (!isReadyForPreload) return@LaunchedEffect
            val minBufferMs = if (memoryTier == DeviceMemoryPolicy.MemoryTier.LOW) {
                LOW_MEM_PRELOAD_START_MIN_BUFFER_MS
            } else {
                PRELOAD_START_MIN_BUFFER_MS
            }
            val waitCapMs = if (memoryTier == DeviceMemoryPolicy.MemoryTier.LOW) {
                LOW_MEM_PRELOAD_WAIT_CAP_MS
            } else {
                PRELOAD_BUFFER_WAIT_CAP_MS
            }
            val coordinator = preloadCoordinator
            val canCoordinatePrimary = coordinator != null &&
                candidateIndex == 0 &&
                !hasAutoRefreshed &&
                typeProbeAttempt == 0 &&
                !useSoftwareFallback
            if (memoryTier == DeviceMemoryPolicy.MemoryTier.LOW && canCoordinatePrimary) {
                val syncTargetKey = currentAttemptKey
                withTimeoutOrNull(
                    LOW_MEM_SOURCE_PRELOAD_SETTLE_DELAY_MS + LOW_MEM_PRELOAD_WAIT_CAP_MS + 500L,
                ) {
                    snapshotFlow { sourcePreloadSyncAttemptKey == syncTargetKey }.first { it }
                }
            }
            withContext(Dispatchers.Main.immediate) {
                var waitedMs = 0L
                while (waitedMs < waitCapMs) {
                    val bufferedAheadMs = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0L)
                    if (bufferedAheadMs >= minBufferMs || !player.playWhenReady) break
                    delay(PRELOAD_POLL_INTERVAL_MS)
                    waitedMs += PRELOAD_POLL_INTERVAL_MS
                }
                if (canCoordinatePrimary) {
                    coordinator!!.awaitPrimarySettled(SOURCE_PRELOAD_WAIT_CAP_MS)
                    orderedUrls = MediaPreloadPlanner.orderDiskPreloadUrls(
                        preloadUrls = preloadUrls,
                        managedUrls = coordinator.currentManagedUrls(),
                    )
                }
            }
        }
        preloader.preload(orderedUrls, preloadQuality)
    }
    DisposableEffect(preloader) {
        onDispose {
            if (preloader === applicationPreloader) {
                preloader.cancel()
            } else {
                preloader.close()
            }
        }
    }
    DisposableEffect(player, lifecycle, preloader) {
        isPlayerPlayWhenReady = player.playWhenReady
        playerPlaybackState = player.playbackState
        fun syncAudioOnlyState() {
            val activeAttempt = latestAttemptKey
            val currentId = player.currentMediaItem?.mediaId
            if (currentId != null && currentId != activeAttempt.mediaId) return
            if (computeAudioOnlyReady(player)) {
                audioOnlyAttemptKey = activeAttempt
                preloadCoordinator?.markActiveHandOffConsumed()
            } else if (audioOnlyAttemptKey == activeAttempt) {
                audioOnlyAttemptKey = null
            }
        }
        val listener = object : Player.Listener {
            override fun onPlayerError(exception: PlaybackException) {
                if (
                    player !== latestPlayer ||
                    player === wedgedPlayerRef.get() ||
                    isExplicitlyClosing ||
                    !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                ) {
                    return
                }
                if (FirstFrameFallbackController.isPlaybackTimeoutException(exception)) {
                    switchStartedAtMs.set(null)
                    switchUsedPreload.set(null)
                    currentTriggerWedgedPlayerRecovery("player_timeout")
                    return
                }
                if (!isLive && player.mediaItemCount > 1) {
                    val queuedUris = currentAdjacentQueue
                        .filter { it.mediaId != currentMediaId }
                        .map { it.url }
                        .toSet()
                    if (PlaybackPlaylistPlanner.isForeignQueuedSourceError(exception, currentActiveUrl, queuedUris)) {
                        PlaybackPlaylistPlanner.extractFailingSourceUri(exception)?.let { failingUri ->
                            failedSpeculativeQueueUrls.add(failingUri)
                        }
                        val curIdx = player.currentMediaItemIndex
                        if (curIdx in 0 until player.mediaItemCount) {
                            if (curIdx + 1 < player.mediaItemCount) {
                                player.removeMediaItems(curIdx + 1, player.mediaItemCount)
                            }
                            if (curIdx > 0) {
                                player.removeMediaItems(0, curIdx)
                            }
                            player.prepare()
                            return
                        }
                    }
                }
                val activeLiveUrl = currentActiveUrl
                if (isLive && exception.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
                    recoveredLiveWindowUrl != activeLiveUrl &&
                    player.isCommandAvailable(Player.COMMAND_SEEK_TO_DEFAULT_POSITION) &&
                    player.isCommandAvailable(Player.COMMAND_PREPARE)
                ) {
                    // The old position no longer exists on the server. Preserve pause intent,
                    // and allow only one automatic recovery for this source until a user retries.
                    recoveredLiveWindowUrl = activeLiveUrl
                    player.seekToDefaultPosition()
                    player.prepare()
                } else {
                    switchStartedAtMs.set(null)
                    switchUsedPreload.set(null)
                    val failureReason = if (FirstFrameFallbackController.isDecoderPlaybackException(exception)) {
                        FallbackFailureReason.DECODER_ERROR
                    } else {
                        FallbackFailureReason.OTHER
                    }
                    currentHandleFallbackFailure(failureReason, currentPlaybackFailureMessage(), false)
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                syncAudioOnlyState()
                val newId = mediaItem?.mediaId
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && !isLive && hasAdjacentHandler && newId != null) {
                    autoAdvancedRenderedMediaId.set(null)
                    val previousId = currentMediaId
                    if (newId != previousId) {
                        currentFlushActiveMediaProgress(previousId)
                        renderedAttemptKey = null
                        val step = PlaybackPlaylistPlanner.computeAutoTransitionStep(
                            queueMediaIds = currentAdjacentQueue.map { it.mediaId },
                            previousMediaId = previousId,
                            newMediaId = newId,
                        )
                        advance(step)
                    }
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                syncAudioOnlyState()
            }

            override fun onRenderedFirstFrame() {
                if (isLive) {
                    recoveredLiveWindowUrl = null
                }
                val currentId = player.currentMediaItem?.mediaId
                if (currentId != null) {
                    autoAdvancedRenderedMediaId.set(currentId)
                }
                val activeAttempt = latestAttemptKey
                if (currentId == null || currentId == activeAttempt.mediaId) {
                    renderedAttemptKey = activeAttempt
                    preloadCoordinator?.markActiveHandOffConsumed()
                    val started = switchStartedAtMs.get()
                    if (started != null && started.first == activeAttempt && switchStartedAtMs.compareAndSet(started, null)) {
                        val preloaded = switchUsedPreload.get()
                        val wasPreloaded = if (preloaded != null && preloaded.first == activeAttempt) {
                            switchUsedPreload.compareAndSet(preloaded, null)
                            preloaded.second
                        } else {
                            false
                        }
                        val elapsedMs = (SystemClock.elapsedRealtime() - started.second).coerceAtLeast(0L)
                        runCatching {
                            Log.i(
                                "MyDvPlayback",
                                "firstFrame mediaId=${activeAttempt.mediaId} preloaded=$wasPreloaded elapsedMs=$elapsedMs",
                            )
                        }
                    }
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                isPlayerPlayWhenReady = playWhenReady
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                playerPlaybackState = playbackState
                syncAudioOnlyState()
                if (playbackState == Player.STATE_ENDED) {
                    currentFlushActiveMediaProgress(player.currentMediaItem?.mediaId ?: currentMediaId)
                    advance(1)
                }
            }
        }
        // Avoid cancelling/restarting preload on initial mount when lifecycle is already STARTED.
        var ignoreInitialStart = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        isLifecycleStarted = ignoreInitialStart
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                isLifecycleStarted = false
                ignoreInitialStart = false
                resumeOnStart = player.playWhenReady
                player.pause()
                preloadCoordinator?.pause()
                preloader.cancel()
            } else if (event == Lifecycle.Event.ON_START) {
                isLifecycleStarted = true
                if (ignoreInitialStart) {
                    ignoreInitialStart = false
                } else {
                    if (resumeOnStart) player.play()
                    preloadCoordinator?.resume()
                    lifecycleResumeTick++
                }
            }
        }
        player.addListener(listener)
        lifecycle.addObserver(observer)
        onDispose {
            if (!isLive) {
                currentFlushActiveMediaProgress(null)
            }
            if (!isExplicitlyClosing) {
                captureCheckpoint()?.let(saveCheckpoint)
            }
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            if (!player.isReleased) {
                runCatching { player.release() }
            }
            preloadCoordinator?.release()
            wedgedPlayerRef.compareAndSet(player, null)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPreviewKeyEvent { keyEvent ->
                val native = keyEvent.nativeKeyEvent
                val view = playerView
                if (
                    shouldOwnFocus &&
                    view != null &&
                    view.isAttachedToWindow &&
                    !view.hasFocus() &&
                    native.keyCode != KeyEvent.KEYCODE_BACK
                ) {
                    view.ensurePlayerFocus()
                    view.dispatchKeyEvent(native)
                } else {
                    false
                }
            },
    ) {
        key(playerRecoveryGeneration) {
            AndroidView(
                factory = { ctx ->
                    RemotePlayerView(ctx).apply {
                        this.player = player
                        isLiveStream = isLive
                        useController = !isLive
                        this.showControllerOnConfirm = showControllerOnConfirm && !isLive
                        allowLiveAdjacentSwitch = hasAdjacentHandler
                        shouldAutoFocus = shouldOwnFocus
                        onConfirmInteraction = { interactionTick++ }
                        this.onDoubleConfirm = currentDoubleConfirm
                        this.onLongConfirm = currentLongConfirm
                        this.onSeekPreviewChanged = { seekPreview = it }
                        onOpenMenu = {
                            val override = currentMenuKeyOverride
                            if (override != null) {
                                override()
                            } else {
                                isMenuVisible = !isMenuVisible
                            }
                        }
                        onAdjacentVideo = { offset ->
                            currentFlushActiveMediaProgress(null)
                            advance(offset)
                        }
                        setShowFastForwardButton(!isLive)
                        setShowRewindButton(!isLive)
                        ensurePlayerFocus()
                    }.also { playerView = it }
                },
                modifier = Modifier.fillMaxSize(),
                update = { view ->
                    if (view.player !== player) view.player = player
                    view.isLiveStream = isLive
                    if (isLive && view.useController) {
                        view.hideController()
                        view.useController = false
                    } else if (!isLive && !view.useController) {
                        view.useController = true
                    }
                    view.showControllerOnConfirm = showControllerOnConfirm && !isLive
                    view.allowLiveAdjacentSwitch = hasAdjacentHandler
                    view.shouldAutoFocus = shouldOwnFocus
                    view.onDoubleConfirm = currentDoubleConfirm
                    view.onLongConfirm = currentLongConfirm
                    view.onSeekPreviewChanged = { seekPreview = it }
                    view.setShowFastForwardButton(!isLive)
                    view.setShowRewindButton(!isLive)
                    if (shouldOwnFocus && !view.hasFocus()) {
                        view.ensurePlayerFocus()
                    }
                },
                onRelease = {
                    if (playerView === it) {
                        playerView = null
                    }
                    it.shouldAutoFocus = false
                    it.onOpenMenu = {}
                    it.onAdjacentVideo = {}
                    it.onConfirmInteraction = {}
                    it.onDoubleConfirm = null
                    it.onLongConfirm = null
                    it.onSeekPreviewChanged = {}
                    val bound = it.player
                    if (bound is ExoPlayer && (bound === wedgedPlayerRef.get() || bound.isReleased)) {
                        // Release wedged player directly without calling PlayerView.setPlayer(null),
                        // avoiding stacking detachSurfaceTimeoutMs on top of releaseTimeoutMs on Main.
                        if (!bound.isReleased) {
                            runCatching { bound.release() }
                        }
                    } else {
                        runCatching { it.player = null }
                    }
                },
            )
        }
        AnimatedVisibility(
            visible = !hasRenderedFirstFrame &&
                !isAudioOnlyReady &&
                error == null &&
                coverUrls.isNotEmpty() &&
                !coverFailed &&
                !isWaitingForNextVideo,
            enter = EnterTransition.None,
            exit = fadeOut(animationSpec = tween(durationMillis = COVER_FADE_OUT_MILLIS)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
            ) {
                FallbackAsyncImage(
                    urls = coverUrls,
                    contentScale = ContentScale.Fit,
                    targetSizePx = coverTargetSizePx,
                    disableCrossfade = true,
                    modifier = Modifier.fillMaxSize(),
                    onAllFailed = { coverFailed = true },
                )
            }
        }
        if (!isLive && danmakuSession != null && danmakuSettings.isEnabled && danmakuSettings.opacity > 0f) {
            key(mediaId) {
                PlayerDanmakuOverlay(
                    player = player,
                    mediaId = mediaId,
                    session = danmakuSession,
                    settings = danmakuSettings,
                    playbackSpeed = playbackSpeed,
                    externalRetryTrigger = danmakuRetryTrigger + externalDanmakuRetryTrigger,
                    onErrorChanged = { hasDanmakuError = it },
                )
            }
        }
        val isDialogOrErrorOpen = error != null || isMenuVisible || isExternalOverlayOpen
        val seekHudVisible = !isLive && isSeekPreviewVisible && !isDialogOrErrorOpen && !isWaitingForNextVideo
        val rawIsBuffering = playerPlaybackState == Player.STATE_BUFFERING &&
            isPlayerPlayWhenReady &&
            error == null &&
            !isExplicitlyClosing &&
            isLifecycleStarted
        var showDebouncedBuffering by remember(mediaId) { mutableStateOf(false) }
        LaunchedEffect(rawIsBuffering, mediaId) {
            if (!rawIsBuffering) {
                showDebouncedBuffering = false
            } else {
                delay(450L)
                showDebouncedBuffering = true
            }
        }
        val readProgressSnapshot: () -> OverlayProgressSnapshot = remember(player, mediaId) {
            {
                if (
                    player.isReleased ||
                    player.playbackState == Player.STATE_IDLE ||
                    player.currentMediaItem?.mediaId != mediaId
                ) {
                    OverlayProgressSnapshot.EMPTY
                } else {
                    OverlayProgressSnapshot(
                        positionMillis = player.currentPosition.coerceAtLeast(0L),
                        durationMillis = player.duration.coerceAtLeast(0L),
                        bufferedMillis = player.bufferedPosition.coerceAtLeast(0L),
                    )
                }
            }
        }
        if (overlayContent != null) {
            val isPaused = !isPlayerPlayWhenReady &&
                playerPlaybackState != Player.STATE_IDLE &&
                error == null
            overlayContent(
                PlaybackOverlayState(
                    isPaused = isPaused,
                    interactionTick = interactionTick,
                    isDialogOrErrorOpen = isDialogOrErrorOpen,
                    isSeeking = seekHudVisible,
                    isBuffering = showDebouncedBuffering,
                    readProgressSnapshot = readProgressSnapshot,
                ),
            )
        }
        DouyinBufferingPill(
            visible = showDebouncedBuffering && !isDialogOrErrorOpen && !seekHudVisible && !isWaitingForNextVideo,
        )
        PlaybackSeekHud(
            stateProvider = { seekPreview },
            visible = seekHudVisible,
        )
        if (isWaitingForNextVideo && error == null && !isMenuVisible) {
            TvPaginationLoadingBar(
                text = "正在加载下一条精彩视频…",
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 36.dp),
            )
        }
        if (error != null || isMenuVisible) {
            val canRetryError = error != null && (activeUrl != null || onRefreshUrl != null)
            PlaybackErrorAndMenuDialog(
                error = error,
                isMenuVisible = isMenuVisible,
                title = title,
                canRetryError = canRetryError,
                hasDanmakuError = hasDanmakuError,
                onRetry = {
                    val priorError = error
                    val wasWedged = lastErrorWasWedged
                    error = null
                    lastErrorWasWedged = false
                    recoveredLiveWindowUrl = null
                    useSoftwareFallback = false
                    hasAttemptedSoftwareFallback = false
                    wedgedRecoveryCountForMedia = 0
                    renderedAttemptKey = null
                    preparedAttemptKey = null
                    audioOnlyAttemptKey = null
                    pendingFallbackPositionMs = null
                    pendingFallbackShouldPlay = null
                    notifiedFallbackToasts.clear()
                    triedOversizeIndices.clear()
                    if (wasWedged) {
                        wedgedPlayerRef.set(player)
                        playerRecoveryGeneration++
                    }
                    if (refreshUrlCallback != null) {
                        isManualRefresh = true
                        pendingFailureError = priorError
                        refreshAttempt++
                    } else if (candidateUrls.size > 1 && candidateIndex != 0) {
                        candidateIndex = 0
                    } else if (hasTypeProbeFailed || !isLive) {
                        typeProbeAttempt++
                    } else if (!wasWedged) {
                        if (player.isCommandAvailable(Player.COMMAND_SEEK_TO_DEFAULT_POSITION)) {
                            player.seekToDefaultPosition()
                        }
                        player.prepare()
                        player.play()
                    }
                },
                onResumePlay = { isMenuVisible = false },
                onClosePlayer = ::handleClose,
                onOpenNavigation = onOpenNavigation,
                onDetails = onDetails,
                onSettings = onSettings,
                onRetryDanmaku = { danmakuRetryTrigger++ },
                allowClosePlayer = allowBackClose,
                onExitApp = onExitApp,
                onSkipNext = if (!isLive && onAdjacent !== NoOpAdjacent) ({
                    flushActiveMediaProgress(null)
                    onAdjacent(1)
                }) else null,
            )
        }
    }
}
